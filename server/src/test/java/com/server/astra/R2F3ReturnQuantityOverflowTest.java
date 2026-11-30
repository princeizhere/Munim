package com.server.astra;

import tools.jackson.databind.JsonNode;
import com.server.model.Customer;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MvcResult;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.SoftAssertions.assertSoftly;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * R2-3: SaleReturnService.create (line 66) merges repeated lines with Integer::sum. Two lines of
 * 1,500,000,000 for the same bill item (each passes @Positive) sum to -1,294,967,296, which passes
 * the "not more than remaining" check (line 95) and goes on into valuation, the bill's due and stock.
 * <p>
 * Correct behaviour: the return is refused (400) and nothing changes: bill due 1, customer due 1,
 * stock 9, nothing returned.
 */
class R2F3ReturnQuantityOverflowTest extends R2TestBase {

    @Test
    void twoHugeLinesForOneItemAreRefused() throws Exception {
        long p = product(firmA, "One Rupee Item", 1, 10);
        Customer c = newCustomer(firmA, "Overflow");
        JsonNode bill = dueBill(firmA, c.getId(), p, 1);                    // Rs 1 due, stock 9
        long billId = bill.path("id").asLong();
        long itemId = bill.path("items").path(0).path("id").asLong();

        MvcResult r = call(owner, firmA, post("/api/v1/bills/" + billId + "/returns"), Map.of(
                "items", List.of(Map.of("billItemId", itemId, "quantity", 1_500_000_000),
                                 Map.of("billItemId", itemId, "quantity", 1_500_000_000)),
                "restock", true));

        Map<String, Object> b = jdbc.queryForMap("SELECT due_amount, returned_amount, refunded_amount FROM bills WHERE id = ?", billId);
        Integer returnedQty = jdbc.queryForObject("SELECT returned_quantity FROM bill_items WHERE id = ?", Integer.class, itemId);
        BigDecimal custDue = jdbc.queryForObject("SELECT total_due FROM customers WHERE id = ?", BigDecimal.class, c.getId());
        int stock = stock(p);
        int whStock = warehouseStock(p);
        List<Map<String, Object>> history = jdbc.queryForList(
                "SELECT change_type, quantity_change, stock_before, stock_after FROM stock_history WHERE product_id = ? ORDER BY id", p);

        r2(3, "return of 2 x 1,500,000,000 of one item -> HTTP " + status(r) + " " + truncate(r.getResponse().getContentAsString()));
        r2(3, "observed: bill " + b + ", item returned_quantity=" + returnedQty + ", customerDue=" + custDue
                + ", product stock=" + stock + ", warehouse stock=" + whStock);
        r2(3, "stock history: " + history);
        r2(3, "expected: HTTP 400; bill due 1, returned 0; returned_quantity 0; customerDue 1; stock 9");

        assertSoftly(s -> {
            s.assertThat(status(r)).as("HTTP status").isEqualTo(400);
            s.assertThat((BigDecimal) b.get("due_amount")).as("bill due").isEqualByComparingTo("1");
            s.assertThat(returnedQty == null ? 0 : returnedQty).as("returned quantity").isZero();
            s.assertThat(custDue).as("customer due").isEqualByComparingTo("1");
            s.assertThat(stock).as("product stock").isEqualTo(9);
        });
    }

    private static String truncate(String s) {
        return s.length() > 400 ? s.substring(0, 400) + "..." : s;
    }
}
