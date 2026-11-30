package com.server.astra;

import tools.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MvcResult;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * A supplier's bill's carting, tax and round-off (13 Nov 2026): the purchase's total and the
 * supplier's due are the bill's grand total, not only its lines (DDS 2289: lines Rs 53,589.50,
 * carting Rs 950, round-off Rs 0.50, total Rs 54,540).
 */
class PurchaseOtherChargesTest extends AstraTestBase {

    private Map<String, Object> purchase(long supplier, long product, Object otherCharges, Object paid) {
        Map<String, Object> req = new HashMap<>();
        req.put("supplierId", supplier);
        req.put("items", List.of(Map.of("productId", product, "quantity", 100, "costPrice", new BigDecimal("535.90"),
                "amount", new BigDecimal("53589.50"), "mrp", new BigDecimal("700"))));
        if (otherCharges != null) req.put("otherCharges", otherCharges);
        req.put("paidAmount", paid);
        return req;
    }

    private BigDecimal due(long supplier) {
        return jdbc.queryForObject("SELECT total_due FROM suppliers WHERE id = ?", BigDecimal.class, supplier);
    }

    @Test
    void theBillsChargesAreInTheTotalAndTheDue_andACancelTakesThemBack() throws Exception {
        long pipe = product(firmA, "PVC Pipe " + run, 600, 0);
        long dds = supplier(firmA, "DDS " + run);

        MvcResult r = call(owner, firmA, post("/api/v1/purchases"), purchase(dds, pipe, new BigDecimal("950.50"), 0));
        assertStatus(r, 201);
        JsonNode p = body(r);
        assertThat(p.path("totalAmount").decimalValue()).isEqualByComparingTo("54540.00");
        assertThat(p.path("otherCharges").decimalValue()).isEqualByComparingTo("950.50");
        assertThat(p.path("dueAmount").decimalValue()).isEqualByComparingTo("54540.00");
        assertThat(due(dds)).as("the supplier is owed the bill's grand total").isEqualByComparingTo("54540.00");

        // Paying the bill's total in full is no longer "more than the purchase".
        MvcResult paidInFull = call(owner, firmA, post("/api/v1/purchases"), purchase(dds, pipe, new BigDecimal("950.50"),
                new BigDecimal("54540")));
        assertStatus(paidInFull, 201);
        assertThat(body(paidInFull).path("dueAmount").decimalValue()).isEqualByComparingTo("0");
        assertThat(due(dds)).isEqualByComparingTo("54540.00");

        // Cancelled: its whole due goes, charges too.
        assertStatus(call(owner, firmA, patch("/api/v1/purchases/" + p.path("id").asLong() + "/cancel")), 200);
        assertThat(due(dds)).isEqualByComparingTo("0");
    }

    @Test
    void aDiscountOnTheWholeBill_lowersTheTotal_butNeverToZero() throws Exception {
        long pipe = product(firmA, "PVC Pipe " + run, 600, 0);
        long dds = supplier(firmA, "DDS " + run);

        MvcResult less = call(owner, firmA, post("/api/v1/purchases"), purchase(dds, pipe, new BigDecimal("-89.50"), 0));
        assertStatus(less, 201);
        assertThat(body(less).path("totalAmount").decimalValue()).isEqualByComparingTo("53500.00");

        MvcResult tooMuch = call(owner, firmA, post("/api/v1/purchases"), purchase(dds, pipe, new BigDecimal("-53589.50"), 0));
        assertStatus(tooMuch, 400);
        assertThat(body(tooMuch).path("error").asString()).contains("Other charges");

        MvcResult noCharges = call(owner, firmA, post("/api/v1/purchases"), purchase(dds, pipe, null, 0));
        assertStatus(noCharges, 201);
        assertThat(body(noCharges).path("totalAmount").decimalValue()).isEqualByComparingTo("53589.50");
        assertThat(body(noCharges).path("otherCharges").isNull()).isTrue();
    }
}
