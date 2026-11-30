package com.server.multifirm;

import tools.jackson.databind.JsonNode;
import com.server.model.Product;
import com.server.repository.ProductRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.MvcResult;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

/**
 * The Bills page and the bill panel read less (performance scan #2 and #9, 30 Oct 2026), with the
 * same values as before:
 * <ul>
 *   <li>GET /bills?view=rows gives the Bill Ledger's rows: the full list's values, without lines,
 *       payments or returns, searched and filtered the same way;</li>
 *   <li>GET /bills/{id}?history=false is the whole bill without its history (the default keeps it),
 *       and still shows a return;</li>
 *   <li>a payment and a cancel answer with the whole bill as it now stands (the panel reads nothing
 *       more), and a retried payment with the same bill;</li>
 *   <li>a delivered bill says whether the firm has more than one godown (the delivery card asked
 *       GET /warehouses for that).</li>
 * </ul>
 */
class BillAnswersTest extends MultiFirmTestBase {

    @Autowired private ProductRepository products;

    private static void assertStatus(MvcResult r, int expected) throws Exception {
        assertThat(r.getResponse().getStatus()).as(r.getResponse().getContentAsString()).isEqualTo(expected);
    }

    private Product product(String name, long price) {
        return products.save(Product.builder().name(name + " " + run).shop(firmA)
                .sellingPrice(BigDecimal.valueOf(price)).costPrice(BigDecimal.valueOf(price - 1))
                .stockQuantity(BigDecimal.valueOf(1000)).unit("PC").build());
    }

    /** A bill in firm A as its owner (walk-in when {@code customerId} is null). */
    private JsonNode bill(Long customerId, Product p, int quantity, long paid) throws Exception {
        Map<String, Object> body = new HashMap<>();
        if (customerId != null) body.put("customerId", customerId);
        body.put("items", List.of(Map.of("productId", p.getId(), "quantity", quantity)));
        body.put("paidAmount", paid);
        if (paid > 0) body.put("paymentMode", "CASH");
        MvcResult r = call(owner, firmA, post("/api/v1/bills"), body);
        assertStatus(r, 201);
        return body(r);
    }

    private JsonNode get200(String url, Map<String, String> params) throws Exception {
        var req = GET(url);
        params.forEach(req::param);
        MvcResult r = call(owner, firmA, req);
        assertStatus(r, 200);
        return body(r);
    }

    private static JsonNode byId(JsonNode page, long id) {
        for (JsonNode b : page.path("content")) if (b.path("id").asLong() == id) return b;
        return null;
    }

    private static void sameMoney(JsonNode a, JsonNode b, String field) {
        assertThat(a.path(field).decimalValue()).as(field).isEqualByComparingTo(b.path(field).decimalValue());
    }

    @Test
    void theLedgerRows_carryTheFullListsValues_withoutLinesOrPayments() throws Exception {
        Product rice = product("Rows Rice", 50);
        JsonNode credit = bill(customerA.getId(), rice, 2, 30);   // part paid
        JsonNode walkIn = bill(null, rice, 1, 50);                 // paid, walk-in

        JsonNode full = get200("/api/v1/bills", Map.of("size", "100"));
        JsonNode rows = get200("/api/v1/bills", Map.of("size", "100", "view", "rows"));
        assertThat(rows.path("totalElements").asLong()).isEqualTo(full.path("totalElements").asLong());
        for (JsonNode made : List.of(credit, walkIn)) {
            JsonNode f = byId(full, made.path("id").asLong());
            JsonNode r = byId(rows, made.path("id").asLong());
            assertThat(f).isNotNull();
            assertThat(r).isNotNull();
            for (String field : List.of("billNumber", "customerName", "createdAt", "createdByName", "status")) {
                assertThat(r.path(field).asString()).as(field).isEqualTo(f.path(field).asString());
            }
            assertThat(r.path("customerId").isNull()).isEqualTo(f.path("customerId").isNull());
            assertThat(r.path("customerId").asLong()).isEqualTo(f.path("customerId").asLong());
            for (String field : List.of("totalAmount", "paidAmount", "dueAmount", "returnedAmount")) sameMoney(r, f, field);
            assertThat(r.has("items")).isFalse();
            assertThat(r.has("payments")).isFalse();
        }
        assertThat(byId(rows, walkIn.path("id").asLong()).path("customerName").asString()).isEqualTo("Walk-in Customer");

        // Searched and filtered as the full list is.
        JsonNode byNumber = get200("/api/v1/bills", Map.of("view", "rows", "q", credit.path("billNumber").asString()));
        assertThat(byNumber.path("content").findValuesAsString("billNumber")).containsExactly(credit.path("billNumber").asString());
        JsonNode byCustomer = get200("/api/v1/bills", Map.of("view", "rows", "customerId", String.valueOf(customerA.getId())));
        assertThat(byCustomer.path("content").findValues("id").stream().map(JsonNode::asLong).toList())
                .containsExactly(credit.path("id").asLong());
        assertThat(get200("/api/v1/bills", Map.of("view", "rows", "size", "5000")).path("size").asInt()).isEqualTo(100);
    }

    @Test
    void aPayment_answersWithTheWholeBill_andARetryWithTheSameBill() throws Exception {
        JsonNode made = bill(customerA.getId(), product("Pay Atta", 100), 3, 50);   // Rs 300, Rs 250 due
        long id = made.path("id").asLong();
        Map<String, Object> pay = Map.of("amount", 40, "paymentMode", "UPI", "clientRequestId", "pay-" + run);

        MvcResult first = call(owner, firmA, post("/api/v1/bills/" + id + "/payments"), pay);
        assertStatus(first, 201);
        JsonNode b = body(first);
        assertThat(b.path("id").asLong()).isEqualTo(id);
        assertThat(b.path("paidAmount").decimalValue()).isEqualByComparingTo("90");
        assertThat(b.path("dueAmount").decimalValue()).isEqualByComparingTo("210");
        assertThat(b.path("payments")).hasSize(2);
        assertThat(b.path("payments").get(1).path("paymentMode").asString()).isEqualTo("UPI");
        assertThat(b.path("payments").get(1).path("receivedByName").asString()).isEqualTo(owner.getName());
        assertThat(b.path("items")).hasSize(1);
        assertThat(b.path("history").isNull() || b.path("history").isMissingNode()).isTrue();
        // What the panel would have read next is what it was given.
        JsonNode read = get200("/api/v1/bills/" + id, Map.of("history", "false"));
        assertThat(b).isEqualTo(read);

        // The same payment sent again: recorded once, and the same bill back.
        MvcResult retry = call(owner, firmA, post("/api/v1/bills/" + id + "/payments"), pay);
        assertStatus(retry, 201);
        assertThat(body(retry).path("dueAmount").decimalValue()).isEqualByComparingTo("210");
        assertThat(body(retry).path("payments")).hasSize(2);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM payments WHERE bill_id = ?", Integer.class, id)).isEqualTo(2);
    }

    @Test
    void aCancel_answersWithTheCancelledBill() throws Exception {
        JsonNode made = bill(customerA.getId(), product("Cancel Dal", 80), 2, 0);
        long id = made.path("id").asLong();
        MvcResult r = call(owner, firmA, patch("/api/v1/bills/" + id + "/cancel"));
        assertStatus(r, 200);
        JsonNode b = body(r);
        assertThat(b.path("status").asString()).isEqualTo("CANCELLED");
        assertThat(b.path("cancelledByName").asString()).isEqualTo(owner.getName());
        assertThat(b.path("items")).hasSize(1);
        assertThat(b.path("delivery").isNull() || b.path("delivery").isMissingNode()).isTrue();
        assertThat(b.path("history").isNull() || b.path("history").isMissingNode()).isTrue();
        assertThat(b).isEqualTo(get200("/api/v1/bills/" + id, Map.of("history", "false")));
    }

    @Test
    void theBillWithoutItsHistory_isOtherwiseTheSame_andStillShowsAReturn() throws Exception {
        JsonNode made = bill(customerA.getId(), product("Return Oil", 120), 3, 0);
        long id = made.path("id").asLong();
        long line = made.path("items").get(0).path("id").asLong();
        MvcResult ret = call(owner, firmA, post("/api/v1/bills/" + id + "/returns"),
                Map.of("items", List.of(Map.of("billItemId", line, "quantity", 1)), "restock", true));
        assertStatus(ret, 201);
        assertThat(body(ret).path("returns")).hasSize(1);
        assertThat(body(ret).path("history").isNull() || body(ret).path("history").isMissingNode()).isTrue();

        JsonNode whole = get200("/api/v1/bills/" + id, Map.of());
        JsonNode panel = get200("/api/v1/bills/" + id, Map.of("history", "false"));
        assertThat(whole.path("history").size()).isGreaterThanOrEqualTo(2);   // made, returned
        assertThat(panel.path("history").isNull() || panel.path("history").isMissingNode()).isTrue();
        assertThat(panel.path("returns")).hasSize(1);
        assertThat(panel.path("items").get(0).path("returnedQuantity").decimalValue()).isEqualByComparingTo("1");
        ((tools.jackson.databind.node.ObjectNode) whole).remove("history");
        ((tools.jackson.databind.node.ObjectNode) panel).remove("history");
        assertThat(panel).isEqualTo(whole);
    }

}
