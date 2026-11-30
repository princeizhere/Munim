package com.server.multifirm;

import tools.jackson.databind.JsonNode;
import com.server.util.BusinessZone;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MvcResult;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

/**
 * Extra charges on a bill (9 Nov 2026): up to 5, each a note (labour, hamali, freight…) and an amount, kept
 * in bill_charges and added before the round-off, so the total still rounds to the rupee. They're in the
 * customer's due, each on its own line on the PDF, the WhatsApp text and the bill link, can be changed,
 * added or taken off by an edit (in the bill's history), and never count as goods: not in the sales of an
 * item, not given back with returned goods.
 */
class BillExtraChargeTest extends VerifyFixtures {

    /** A product of firm A at {@code price}, 100 kg in stock. */
    private long product(String price) throws Exception {
        MvcResult r = call(owner, firmA, post("/api/v1/products"), Map.of(
                "name", "Haldi " + run + " " + seq(), "sellingPrice", new BigDecimal(price), "stockQuantity", 100, "unit", "kg"));
        assertStatus(r, 201);
        return body(r).path("id").asLong();
    }

    /** Charges as sent: note, amount, note, amount… (a note may be null). */
    private static List<Map<String, Object>> charges(Object... noteAmount) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (int i = 0; i < noteAmount.length; i += 2) {
            Map<String, Object> c = new HashMap<>();
            c.put("note", noteAmount[i]);
            c.put("amount", noteAmount[i + 1]);
            out.add(c);
        }
        return out;
    }

    private MvcResult create(long productId, String qty, Object paid, List<Map<String, Object>> charges) throws Exception {
        Map<String, Object> req = new HashMap<>();
        req.put("customerId", customerA.getId());
        req.put("items", List.of(Map.of("productId", productId, "quantity", new BigDecimal(qty))));
        req.put("paidAmount", paid);
        if (paid instanceof Number n && n.doubleValue() > 0) req.put("paymentMode", "CASH");
        if (charges != null) req.put("charges", charges);
        return call(owner, firmA, post("/api/v1/bills"), req);
    }

    /** An edit; {@code charges} null sends none (as an older app does). */
    private MvcResult edit(long billId, long productId, String qty, List<Map<String, Object>> charges) throws Exception {
        Map<String, Object> req = new HashMap<>();
        req.put("customerId", customerA.getId());
        req.put("items", List.of(Map.of("productId", productId, "quantity", new BigDecimal(qty))));
        if (charges != null) req.put("charges", charges);
        return call(owner, firmA, put("/api/v1/bills/" + billId), req);
    }

    private long kept(long billId) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM bill_charges WHERE bill_id = ?", Long.class, billId);
    }

    @Test
    void severalCharges_goInBeforeTheRoundOff_andIntoAPartialDue_eachOnItsLineOnPdfWhatsAppAndTheLink() throws Exception {
        long haldi = product("33.33");
        // 2.5 × 33.33 = 83.33; + 50.25 hamali + 10.10 freight = 143.68; rounded: + 0.32 = 144. Paid 100: 44 due.
        MvcResult r = create(haldi, "2.5", 100, charges("  Hamali ", new BigDecimal("50.25"), "Freight", new BigDecimal("10.10")));
        assertStatus(r, 201);
        JsonNode bill = body(r);
        assertThat(bill.path("subtotal").decimalValue()).isEqualByComparingTo("83.33");
        assertThat(bill.path("charges")).hasSize(2);
        assertThat(bill.path("charges").get(0).path("note").asString()).isEqualTo("Hamali");
        assertThat(bill.path("charges").get(0).path("amount").decimalValue()).isEqualByComparingTo("50.25");
        assertThat(bill.path("charges").get(1).path("note").asString()).isEqualTo("Freight");
        assertThat(bill.path("roundOff").decimalValue()).isEqualByComparingTo("0.32");
        assertThat(bill.path("totalAmount").decimalValue()).isEqualByComparingTo("144");
        assertThat(bill.path("dueAmount").decimalValue()).isEqualByComparingTo("44");
        assertThat(customerDue(customerA.getId())).isEqualByComparingTo("44");
        long id = bill.path("id").asLong();
        assertThat(kept(id)).isEqualTo(2);

        MvcResult pdf = call(owner, firmA, get("/api/v1/bills/" + id + "/pdf"));
        assertStatus(pdf, 200);
        try (PDDocument doc = Loader.loadPDF(pdf.getResponse().getContentAsByteArray())) {
            String text = new PDFTextStripper().getText(doc);
            assertThat(text).contains("Hamali").contains("50.25").contains("Freight").contains("10.10").contains("144");
        }
        String share = body(call(owner, firmA, get("/api/v1/bills/" + id + "/share-text"))).path("text").asString();
        assertThat(share).contains("Hamali: +Rs 50.25").contains("Freight: +Rs 10.10")
                .contains("Round off: ").contains("*Total: Rs 144.00*");

        MvcResult shared = mvc.perform(as(owner, firmA, post("/api/v1/bills/" + id + "/whatsapp/send"))
                .header("Origin", "http://localhost").content("{}")).andReturn();
        assertStatus(shared, 200);
        MvcResult pub = mvc.perform(get("/api/v1/public/bills/" + body(shared).path("token").asString())
                .with(x -> { x.setRemoteAddr("10.77.0.9"); return x; })).andReturn();
        assertStatus(pub, 200);
        JsonNode link = body(pub);
        assertThat(link.path("charges")).hasSize(2);
        assertThat(link.path("charges").get(0).path("note").asString()).isEqualTo("Hamali");
        assertThat(link.path("charges").get(1).path("note").asString()).isEqualTo("Freight");
        assertThat(link.path("charges").get(1).path("amount").decimalValue()).isEqualByComparingTo("10.10");
        assertThat(link.path("total").decimalValue()).isEqualByComparingTo("144");

    }

    @Test
    void returningEveryItem_neverGivesTheChargesBack_theyStayDue() throws Exception {
        // Owner, 13 Nov 2026: labour and other extra charges are never refunded, not even when every
        // item comes back. Goods Rs 30 + labour Rs 20 = Rs 50, all due.
        long haldi = product("10");
        JsonNode bill = body(create(haldi, "3", 0, charges("Labour", 20)));
        long billId = bill.path("id").asLong();
        long itemId = bill.path("items").get(0).path("id").asLong();
        assertThat(bill.path("totalAmount").decimalValue()).isEqualByComparingTo("50");

        MvcResult back = call(owner, firmA, post("/api/v1/bills/" + billId + "/returns"),
                Map.of("items", List.of(Map.of("billItemId", itemId, "quantity", new BigDecimal("3")))));
        assertStatus(back, 201);
        JsonNode after = body(back);
        assertThat(after.path("returnedAmount").decimalValue()).as("the goods only").isEqualByComparingTo("30");
        assertThat(after.path("dueAmount").decimalValue()).as("the labour is still owed").isEqualByComparingTo("20");
        assertThat(customerDue(customerA.getId())).isEqualByComparingTo("20");
    }

    @Test
    void aDueBill_chargesWithoutANote_printAsExtraCharge_andTheWholeTotalIsDue() throws Exception {
        long haldi = product("10");
        JsonNode bill = body(create(haldi, "3", 0, charges(null, 15, "   ", 5)));
        assertThat(bill.path("totalAmount").decimalValue()).isEqualByComparingTo("50");
        assertThat(bill.path("dueAmount").decimalValue()).isEqualByComparingTo("50");
        assertThat(bill.path("charges").get(0).path("note").isNull()).isTrue();
        assertThat(bill.path("charges").get(1).path("note").isNull()).isTrue();
        assertThat(customerDue(customerA.getId())).isEqualByComparingTo("50");
        String share = body(call(owner, firmA, get("/api/v1/bills/" + bill.path("id").asLong() + "/share-text"))).path("text").asString();
        assertThat(share).contains("Extra charge: +Rs 15.00").contains("Extra charge: +Rs 5.00");
    }

    @Test
    void anEdit_changesAddsAndTakesOffCharges_noListKeepsThem_andTheHistorySaysSo() throws Exception {
        long haldi = product("10");
        long id = body(create(haldi, "3", 0, charges("Labour", 50))).path("id").asLong();
        assertThat(customerDue(customerA.getId())).isEqualByComparingTo("80");

        // Changed: 30 + 20.40 = 50.40, rounded to 50.
        MvcResult changed = edit(id, haldi, "3", charges("Freight", new BigDecimal("20.40")));
        assertStatus(changed, 200);
        assertThat(body(changed).path("charges")).hasSize(1);
        assertThat(body(changed).path("charges").get(0).path("note").asString()).isEqualTo("Freight");
        assertThat(body(changed).path("totalAmount").decimalValue()).isEqualByComparingTo("50");
        assertThat(customerDue(customerA.getId())).isEqualByComparingTo("50");
        String history = jdbc.queryForObject("SELECT CAST(changes AS text) FROM audit_log WHERE shop_id = ? AND action = 'BILL_EDITED'"
                + " AND entity_id = ? ORDER BY id DESC LIMIT 1", String.class, firmA.getId(), id);
        assertThat(history).contains("Extra charges").contains("Labour").contains("Freight");

        // One added: 30 + 20.40 + 9.60 = 60.
        MvcResult added = edit(id, haldi, "3", charges("Freight", new BigDecimal("20.40"), "Hamali", new BigDecimal("9.60")));
        assertStatus(added, 200);
        assertThat(body(added).path("charges")).hasSize(2);
        assertThat(body(added).path("charges").get(1).path("note").asString()).isEqualTo("Hamali");
        assertThat(body(added).path("totalAmount").decimalValue()).isEqualByComparingTo("60");
        assertThat(kept(id)).isEqualTo(2);

        // An older app sends no list: the charges stay.
        MvcResult older = edit(id, haldi, "3", null);
        assertStatus(older, 200);
        assertThat(body(older).path("charges")).hasSize(2);
        assertThat(body(older).path("totalAmount").decimalValue()).isEqualByComparingTo("60");

        // One taken off, then all.
        MvcResult one = edit(id, haldi, "3", charges("Hamali", new BigDecimal("9.60")));
        assertThat(body(one).path("totalAmount").decimalValue()).isEqualByComparingTo("40");
        assertThat(kept(id)).isEqualTo(1);
        MvcResult removed = edit(id, haldi, "3", List.of());
        assertStatus(removed, 200);
        assertThat(body(removed).path("charges")).isEmpty();
        assertThat(body(removed).path("totalAmount").decimalValue()).isEqualByComparingTo("30");
        assertThat(customerDue(customerA.getId())).isEqualByComparingTo("30");
        assertThat(kept(id)).isZero();
    }

    @Test
    void atMost5Charges_eachAbove0_atMost8DigitsAnd2Decimals_andANoteAtMost60() throws Exception {
        long haldi = product("10");
        assertStatus(create(haldi, "1", 0, charges("a", 1, "b", 1, "c", 1, "d", 1, "e", 1, "f", 1)), 400);
        assertStatus(create(haldi, "1", 0, charges("Labour", -5)), 400);
        assertStatus(create(haldi, "1", 0, charges("Labour", 0)), 400);
        assertStatus(create(haldi, "1", 0, charges("Labour", null)), 400);
        assertStatus(create(haldi, "1", 0, charges("Labour", new BigDecimal("1.234"))), 400);
        assertStatus(create(haldi, "1", 0, charges("Labour", new BigDecimal("123456789"))), 400);
        assertStatus(create(haldi, "1", 0, charges("x".repeat(61), 5)), 400);
        // Five is fine; none (an empty list) is no charge.
        JsonNode five = body(create(haldi, "1", 0, charges("a", 1, "b", 1, "c", 1, "d", 1, "e", 1)));
        assertThat(five.path("charges")).hasSize(5);
        assertThat(five.path("totalAmount").decimalValue()).isEqualByComparingTo("15");
        JsonNode none = body(create(haldi, "1", 0, List.of()));
        assertThat(none.path("charges")).isEmpty();
        assertThat(none.path("totalAmount").decimalValue()).isEqualByComparingTo("10");
    }
}
