package com.server.astra4;

import tools.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MvcResult;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * A4-2 (medium): a Cashier sells a Rs 1 product as 500 lines of 0.004 each. Every line total
 * (1 x 0.004 = 0.004) rounds to Rs 0.00, so the bill is Rs 0 while 2 whole units leave stock.
 * <p>
 * Correct behaviour: the Cashier can't take goods for free this way. Either the bill is refused
 * and the stock stays at 2, or, if it is saved, it charges what 2 units cost (Rs 2, to the paisa).
 */
class A4F2FractionalLinesTest extends A4TestBase {

    @Test
    void a4_2_cashier_500LinesOf0_004_doesNotTakeTwoUnitsForFree() throws Exception {
        long p = product(firmA, "Rs1 item " + run, 1, 2);
        BigDecimal stockBefore = stock(p);
        BigDecimal whBefore = warehouseStock(p);

        List<Map<String, Object>> items = new ArrayList<>();
        for (int i = 0; i < 500; i++) {
            items.add(Map.of("productId", p, "quantity", new BigDecimal("0.004"), "unitPrice", 1));
        }
        Map<String, Object> req = new HashMap<>();
        req.put("items", items);
        req.put("paidAmount", 0);
        MvcResult r = call(cashier, firmA, post("/api/v1/bills"), req);

        JsonNode bill = body(r);
        BigDecimal stockAfter = stock(p);
        BigDecimal whAfter = warehouseStock(p);
        log("A4-2", "cashier POST /bills (500 x 0.004 of a Rs 1 product, paid 0) -> HTTP " + status(r));
        if (status(r) == 201) {
            log("A4-2", "bill " + bill.path("billNumber").asString() + ": subtotal " + bill.path("subtotal").asString()
                    + ", total " + bill.path("totalAmount").asString() + ", paid " + bill.path("paidAmount").asString()
                    + ", due " + bill.path("dueAmount").asString() + ", lines " + bill.path("items").size());
        } else {
            log("A4-2", "refused: " + r.getResponse().getContentAsString());
        }
        log("A4-2", "product stock " + stockBefore + " -> " + stockAfter + "; warehouse_stock " + whBefore + " -> " + whAfter);

        boolean stockLeft = stockBefore.compareTo(stockAfter) != 0;
        if (stockLeft) {
            BigDecimal taken = stockBefore.subtract(stockAfter);
            assertThat(bill.path("totalAmount").decimalValue())
                    .as("%s units left stock, so the bill must charge Rs %s, not Rs %s",
                            taken, taken, bill.path("totalAmount").asString())
                    .isGreaterThanOrEqualTo(taken.multiply(BigDecimal.ONE).setScale(2, java.math.RoundingMode.HALF_UP));
        } else {
            assertThat(status(r)).as("nothing left stock, so the bill must have been refused").isGreaterThanOrEqualTo(400);
        }
    }

    /**
     * The fix (27 Oct 2026): lines of one product at one price are one line, so the 500 lines
     * above are 2 units at Rs 2.00; and a catalogue line that still comes to Rs 0.00 is refused
     * unless the person may set prices (the Owner may give goods free; a Cashier may not).
     */
    @Test
    void a4_2_sameProductAndPriceAreOneLine_andAFreeLineNeedsPriceRights() throws Exception {
        long p = product(firmA, "Rs1 merged " + run, 1, 5);
        MvcResult made = call(owner, firmA, post("/api/v1/customers"), Map.of("name", "Cust " + run));
        assertThat(status(made)).isIn(200, 201);
        long customer = body(made).path("id").asLong();
        List<Map<String, Object>> items = new ArrayList<>();
        for (int i = 0; i < 500; i++) items.add(Map.of("productId", p, "quantity", new BigDecimal("0.004"), "unitPrice", 1));
        MvcResult merged = call(cashier, firmA, post("/api/v1/bills"), Map.of("customerId", customer, "items", items, "paidAmount", 0));
        log("A4-2", "cashier, with a customer: 500 x 0.004 -> HTTP " + status(merged) + " " + body(merged).path("items"));
        assertStatus(merged, 201);
        assertThat(body(merged).path("items")).hasSize(1);
        assertThat(body(merged).path("items").get(0).path("quantity").decimalValue()).isEqualByComparingTo("2");
        assertThat(body(merged).path("totalAmount").decimalValue()).isEqualByComparingTo("2.00");

        Map<String, Object> tiny = Map.of("customerId", customer,
                "items", List.of(Map.of("productId", p, "quantity", new BigDecimal("0.004"))), "paidAmount", 0);
        MvcResult cashierTiny = call(cashier, firmA, post("/api/v1/bills"), tiny);
        log("A4-2", "cashier: one line of 0.004 x Rs 1 -> HTTP " + status(cashierTiny) + " " + body(cashierTiny).path("error").asString());
        assertStatus(cashierTiny, 400);
        assertThat(body(cashierTiny).path("error").asString()).contains("too small to bill");
        assertThat(stock(p)).as("nothing left stock for the refused bill").isEqualByComparingTo("3");

        MvcResult ownerTiny = call(owner, firmA, post("/api/v1/bills"), tiny);
        log("A4-2", "owner: the same line -> HTTP " + status(ownerTiny));
        assertStatus(ownerTiny, 201);
    }
}
