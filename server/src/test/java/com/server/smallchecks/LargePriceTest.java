package com.server.smallchecks;

import tools.jackson.databind.JsonNode;
import com.server.exception.GlobalExceptionHandler;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.sql.SQLException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.regex.Pattern;

import static org.assertj.core.api.SoftAssertions.assertSoftly;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

/**
 * Small check 2 (roadmap, 27 Oct 2026): a price over 10 digits is said to fail at the database
 * instead of with a friendly message.
 * <p>
 * Every money input where a price or an amount is typed gets 12345678901 (11 digits, inside
 * Amounts' 11-digit bound, so it passes the JSON reader) and 1e15 (written as typed, outside it).
 * 123456789 (9 digits) is sent too, to find where the database's own limit is: most price columns
 * are numeric(10,2), which holds at most Rs 9,99,99,999.99.
 * <p>
 * Correct: each is refused with a 400 and a message a shopkeeper can act on. A 500, a 409 ("saved
 * by someone else") or SQL text in the answer is the bug. Every outcome is printed as
 * {@code [SMALL-2]} lines, so one run gives the whole table.
 */
class LargePriceTest extends SmallChecksBase {

    @Autowired private GlobalExceptionHandler errors;

    private static final List<String> VALUES = List.of("123456789", "12345678901", "1e15");
    /** An answer that isn't friendly: the database's words, or a misleading reason. */
    private static final Pattern UNFRIENDLY = Pattern.compile(
            "(?i)unexpected error|numeric field overflow|SQL|ERROR:|could not execute|saved by someone else|constraint|precision");

    private record Outcome(String input, String value, int status, String answer) {
        boolean friendly() {
            return status == 400 && !UNFRIENDLY.matcher(answer).find();
        }
    }

    private static void line(String s) {
        System.out.println("[SMALL-2] " + s);
    }

    /** The answer's message (and validation details), short. */
    private String answer(MvcResult r) throws Exception {
        JsonNode b = body(r);
        String msg = b.isString() ? b.asString() : b.path("error").asString(b.toString());
        if (b.has("details")) msg += " " + b.path("details");
        msg = msg.replaceAll("\\s+", " ");
        return msg.length() > 220 ? msg.substring(0, 220) + "…" : msg;
    }

    private Outcome send(String input, String value, Supplier<MockHttpServletRequestBuilder> req,
                         Function<String, String> bodyFor) throws Exception {
        MvcResult r = callRaw(owner, firmA, req.get(), bodyFor.apply(value));
        Outcome o = new Outcome(input, value, status(r), answer(r));
        line(String.format("%-34s %-12s -> %d  %s", input, value, o.status(), o.answer()));
        return o;
    }

    @Test
    void everyMoneyInput_refusesHugeAmounts_withAFriendly400() throws Exception {
        long productId = product(firmA, "Rice", 100, 1000);
        String productName = body(call(owner, firmA, get("/api/v1/products/" + productId))).path("name").asString();
        long supplierId = supplier(firmA, "Supplier");
        long customerId = customerA.getId();
        // A due on the customer and on the supplier, so the payments have something to pay.
        long billId = dueBill(firmA, customerId, productId, 1).path("id").asLong();
        assertStatus(call(owner, firmA, post("/api/v1/purchases"), Map.of("supplierId", supplierId,
                "items", List.of(Map.of("productId", productId, "quantity", 1, "costPrice", 80)), "paidAmount", 0)), 201);
        // An opening due to edit.
        assertStatus(call(owner, firmA, post("/api/v1/customers/opening-dues"), Map.of("lines", List.of(
                Map.of("customerId", customerId, "writtenRef", "P-" + run, "amount", 500, "source", "TYPED")))), 201);
        long dueId = jdbc.queryForObject("SELECT id FROM customer_opening_dues WHERE customer_id = ? ORDER BY id DESC LIMIT 1",
                Long.class, customerId);
        String today = LocalDate.now().toString();
        long productsBefore = jdbc.queryForObject("SELECT count(*) FROM products WHERE shop_id = ?", Long.class, firmA.getId());

        line("input                              value        -> status  answer");
        List<Outcome> out = new ArrayList<>();
        for (String v : VALUES) {
            out.add(send("product create: selling price", v, () -> post("/api/v1/products"),
                    x -> "{\"name\":\"Big " + run + " " + seq() + "\",\"sellingPrice\":" + x + ",\"stockQuantity\":1}"));
            out.add(send("product create: cost price", v, () -> post("/api/v1/products"),
                    x -> "{\"name\":\"Big " + run + " " + seq() + "\",\"sellingPrice\":100,\"costPrice\":" + x + ",\"stockQuantity\":1}"));
            out.add(send("product edit: selling price", v, () -> put("/api/v1/products/" + productId),
                    x -> "{\"name\":\"" + productName + "\",\"sellingPrice\":" + x + "}"));
            out.add(send("product edit: cost price", v, () -> put("/api/v1/products/" + productId),
                    x -> "{\"name\":\"" + productName + "\",\"sellingPrice\":100,\"costPrice\":" + x + "}"));
            out.add(send("bill line unitPrice (Owner)", v, () -> post("/api/v1/bills"),
                    x -> "{\"customerId\":" + customerId + ",\"items\":[{\"productId\":" + productId
                            + ",\"quantity\":1,\"unitPrice\":" + x + "}],\"paidAmount\":0}"));
            out.add(send("bill custom line price", v, () -> post("/api/v1/bills"),
                    x -> "{\"customerId\":" + customerId + ",\"items\":[{\"customName\":\"Loose item\",\"quantity\":1,\"unitPrice\":"
                            + x + "}],\"paidAmount\":0}"));
            out.add(send("purchase line cost", v, () -> post("/api/v1/purchases"),
                    x -> "{\"supplierId\":" + supplierId + ",\"items\":[{\"productId\":" + productId
                            + ",\"quantity\":1,\"costPrice\":" + x + "}],\"paidAmount\":0}"));
            out.add(send("customer payment (lump sum)", v, () -> post("/api/v1/customers/" + customerId + "/payments"),
                    x -> "{\"amount\":" + x + ",\"paymentMode\":\"CASH\",\"allocation\":\"LUMP_SUM\"}"));
            out.add(send("supplier payment", v, () -> post("/api/v1/suppliers/" + supplierId + "/payments"),
                    x -> "{\"amount\":" + x + ",\"paymentMode\":\"CASH\"}"));
            out.add(send("opening dues import", v, () -> post("/api/v1/customers/opening-dues"),
                    x -> "{\"lines\":[{\"customerId\":" + customerId + ",\"writtenRef\":\"BIG-" + seq() + "\",\"amount\":" + x
                            + ",\"source\":\"TYPED\"}]}"));
            out.add(send("opening due edit", v, () -> put("/api/v1/customers/" + customerId + "/opening-dues/" + dueId),
                    x -> "{\"amount\":" + x + "}"));
            out.add(send("bill discount (flat)", v, () -> post("/api/v1/bills"),
                    x -> "{\"customerId\":" + customerId + ",\"items\":[{\"productId\":" + productId
                            + ",\"quantity\":1}],\"discountAmount\":" + x + ",\"discountType\":\"FLAT\",\"paidAmount\":0}"));
            out.add(send("bill discount (percent)", v, () -> post("/api/v1/bills"),
                    x -> "{\"customerId\":" + customerId + ",\"items\":[{\"productId\":" + productId
                            + ",\"quantity\":1}],\"discountAmount\":" + x + ",\"discountType\":\"PERCENT\",\"paidAmount\":0}"));
            // Not on the list, but typed too: the amount paid at billing, a payment on a bill, a bill edit.
            out.add(send("(extra) bill paid amount", v, () -> post("/api/v1/bills"),
                    x -> "{\"customerId\":" + customerId + ",\"items\":[{\"productId\":" + productId
                            + ",\"quantity\":1}],\"paidAmount\":" + x + "}"));
            out.add(send("(extra) payment on a bill", v, () -> post("/api/v1/bills/" + billId + "/payments"),
                    x -> "{\"amount\":" + x + ",\"paymentMode\":\"CASH\"}"));
            out.add(send("(extra) bill edit unitPrice", v, () -> put("/api/v1/bills/" + billId),
                    x -> "{\"customerId\":" + customerId + ",\"items\":[{\"productId\":" + productId
                            + ",\"quantity\":1,\"unitPrice\":" + x + "}]}"));
        }

        long productsAfter = jdbc.queryForObject("SELECT count(*) FROM products WHERE shop_id = ?", Long.class, firmA.getId());
        line("products in the firm before/after: " + productsBefore + "/" + productsAfter + " (nothing half-saved if equal)");
        long bad = out.stream().filter(o -> !o.friendly()).count();
        line(bad + " of " + out.size() + " answers are not a friendly 400:");
        out.stream().filter(o -> !o.friendly()).forEach(o ->
                line("  NOT FRIENDLY  " + o.input() + " = " + o.value() + " -> " + o.status() + " " + o.answer()));

        assertSoftly(s -> {
            for (Outcome o : out) {
                s.assertThat(o.friendly()).as(o.input() + " = " + o.value() + " -> " + o.status() + " " + o.answer()).isTrue();
            }
        });
    }

    /**
     * Each price within its column, but what it adds up to isn't: a line (price x quantity, a
     * numeric(10,2) column), a bill's total (numeric(12,2)), a payment taken at billing
     * (numeric(10,2)), a purchase line. Refused with a 400 that says so, before anything is saved;
     * and an amount that still reaches the database too large is a 400, not "saved by someone else".
     */
    @Test
    void totalsThatWouldOverflowTheirColumns_areRefusedBeforeSaving() throws Exception {
        long productId = product(firmA, "Gold", 90_000_000, 1000);
        long supplierId = supplier(firmA, "Supplier");
        long customerId = customerA.getId();
        long billsBefore = jdbc.queryForObject("SELECT count(*) FROM bills WHERE shop_id = ?", Long.class, firmA.getId());
        StringBuilder many = new StringBuilder();
        for (int i = 0; i < 101; i++) {
            many.append(i == 0 ? "" : ",").append("{\"customName\":\"Bar ").append(i).append("\",\"quantity\":1,\"unitPrice\":99999999}");
        }
        List<Outcome> out = List.of(
                send("bill line: price x quantity", "90000000 x 2", () -> post("/api/v1/bills"),
                        x -> "{\"customerId\":" + customerId + ",\"items\":[{\"productId\":" + productId + ",\"quantity\":2}],\"paidAmount\":0}"),
                send("bill total: 101 lines", "101 x 99999999", () -> post("/api/v1/bills"),
                        x -> "{\"customerId\":" + customerId + ",\"items\":[" + many + "],\"paidAmount\":0}"),
                send("payment at billing", "120000000", () -> post("/api/v1/bills"),
                        x -> "{\"customerId\":" + customerId + ",\"items\":[{\"customName\":\"A\",\"quantity\":1,\"unitPrice\":60000000},"
                                + "{\"customName\":\"B\",\"quantity\":1,\"unitPrice\":60000000}],\"paidAmount\":120000000,\"paymentMode\":\"CASH\"}"),
                send("purchase line: cost x quantity", "90000000 x 2", () -> post("/api/v1/purchases"),
                        x -> "{\"supplierId\":" + supplierId + ",\"items\":[{\"productId\":" + productId
                                + ",\"quantity\":2,\"costPrice\":90000000}],\"paidAmount\":0}"));
        var tooLarge = errors.handleDataIntegrity(new DataIntegrityViolationException("could not execute statement",
                new SQLException("ERROR: numeric field overflow", "22003")));
        line("a numeric overflow that reaches the database -> " + tooLarge.getStatusCode().value() + " " + tooLarge.getBody());
        long billsAfter = jdbc.queryForObject("SELECT count(*) FROM bills WHERE shop_id = ?", Long.class, firmA.getId());

        assertSoftly(s -> {
            for (Outcome o : out) s.assertThat(o.friendly()).as(o.input() + " -> " + o.status() + " " + o.answer()).isTrue();
            s.assertThat(out.get(0).answer()).contains("more than one line can be");
            s.assertThat(out.get(1).answer()).contains("more than one bill can be");
            s.assertThat(out.get(2).answer()).contains("more than one payment can be");
            s.assertThat(out.get(3).answer()).contains("more than one line can be");
            s.assertThat(billsAfter).as("no bill saved").isEqualTo(billsBefore);
            s.assertThat(tooLarge.getStatusCode().value()).isEqualTo(400);
            s.assertThat(String.valueOf(tooLarge.getBody())).contains("An amount is too large");
        });
    }
}
