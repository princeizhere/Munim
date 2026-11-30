package com.server.multifirm;

import tools.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MvcResult;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * B5-1 (server half): BillService.create uses any non-null unitPrice as given, so a
 * catalog line at Rs 0 is saved and its stock deducted. Correct behaviour: a catalog line
 * priced at 0 is refused (as custom lines already are), and nothing is saved.
 */
class VerifyZeroPriceBillTest extends VerifyFixtures {

    private long billCount() {
        return jdbc.queryForObject("SELECT count(*) FROM bills WHERE shop_id = ?", Long.class, firmA.getId());
    }

    @Test
    void billForACatalogProductAtRs0IsRefused() throws Exception {
        long product = product(firmA, "Tata Salt", 28, 50, null);
        long billsBefore = billCount();

        MvcResult r = call(owner, firmA, post("/api/v1/bills"), Map.of(
                "items", List.of(Map.of("productId", product, "quantity", 2, "unitPrice", 0)),
                "paidAmount", 0));
        JsonNode b = body(r);
        System.out.println("[VERIFY B5-1] catalog line (selling price 28) sent at unitPrice 0 -> "
                + r.getResponse().getStatus() + " unitPrice=" + b.path("items").path(0).path("unitPrice")
                + " total=" + b.path("totalAmount") + " | stock after=" + stock(product)
                + " | bills saved=" + (billCount() - billsBefore));
        assertThat(r.getResponse().getStatus()).as("bill with a Rs 0 catalog line").isEqualTo(400);
        assertThat(billCount()).isEqualTo(billsBefore);
        assertThat(stock(product)).isEqualTo(50);
    }

    @Test
    void control_noPriceSentUsesTheSellingPrice() throws Exception {
        long product = product(firmA, "Tata Salt", 28, 50, null);
        MvcResult r = call(owner, firmA, post("/api/v1/bills"), Map.of(
                "items", List.of(Map.of("productId", product, "quantity", 2)), "paidAmount", 56, "paymentMode", "CASH"));
        assertStatus(r, 201);
        assertThat(body(r).path("items").get(0).path("unitPrice").decimalValue()).isEqualByComparingTo("28");
    }
}
