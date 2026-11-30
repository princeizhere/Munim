package com.server.astra;

import tools.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MvcResult;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * AS-3: PurchaseService.cancel takes back at most what the receiving warehouse holds now
 * (lines 171-173), yet always reverses the whole unpaid due and marks the purchase CANCELLED
 * (lines 178-187).
 * <p>
 * Scenario: 10 units at Rs 100 on credit into warehouse A, all 10 moved to B, then cancel.
 * Correct behaviour: either the cancel is refused (due and stock stay), or it succeeds and
 * the 10 units leave stock as the Rs 1,000 due is removed. Never "due gone, goods kept".
 */
class Astra3PurchaseCancelAfterTransferTest extends AstraTestBase {

    @Test
    void cancellingAPurchaseWhoseGoodsWereMovedNeverDropsTheDueButKeepsTheGoods() throws Exception {
        long whA = defaultWarehouseId(firmA);
        long whB = warehouse(firmA, "Godown B", false);
        long product = product(firmA, "Rice", 50, 0);
        long supplier = supplier(firmA, "Rice Supplier");

        MvcResult created = call(owner, firmA, post("/api/v1/purchases"), purchaseBody(supplier, product, 10, 100));
        assertStatus(created, 201);
        long purchaseId = body(created).path("id").asLong();
        assertThat(stock(product)).isEqualTo(10);
        assertThat(supplierDue(supplier)).isEqualByComparingTo("1000");

        MvcResult moved = call(owner, firmA, post("/api/v1/inventory/transfer"), Map.of(
                "fromWarehouseId", whA, "toWarehouseId", whB,
                "items", List.of(Map.of("productId", product, "quantity", 10))));
        assertStatus(moved, 204);
        log("AS-3", "before cancel: stock=" + stock(product) + " byWarehouse=" + stockByWarehouse(product)
                + " (A=" + whA + ", B=" + whB + ") supplierDue=" + supplierDue(supplier));

        MvcResult cancel = call(owner, firmA, patch("/api/v1/purchases/" + purchaseId + "/cancel"));
        JsonNode res = body(cancel);
        int stockAfter = stock(product);
        BigDecimal dueAfter = supplierDue(supplier);
        String statusAfter = jdbc.queryForObject("SELECT status FROM purchases WHERE id = ?", String.class, purchaseId);
        Integer removed = jdbc.queryForObject("SELECT COALESCE(SUM(quantity_change), 0) FROM stock_history "
                + "WHERE product_id = ? AND change_type = 'PURCHASE_CANCELLED'", Integer.class, product);
        log("AS-3", "cancel -> HTTP " + status(cancel) + " purchase.status=" + statusAfter
                + " stock=" + stockAfter + " byWarehouse=" + stockByWarehouse(product)
                + " supplierDue=" + dueAfter + " unitsTakenBackByCancel=" + removed
                + (status(cancel) == 200 ? "" : " body=" + res));

        if (status(cancel) == 200) {
            assertThat(stockAfter).as("cancel removed the Rs 1,000 due but left the 10 units in stock").isZero();
        } else {
            assertThat(dueAfter).as("refused cancel changed the due").isEqualByComparingTo("1000");
            assertThat(stockAfter).as("refused cancel changed stock").isEqualTo(10);
        }
    }
}
