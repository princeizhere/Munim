package com.server.astra;

import tools.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MvcResult;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * AS-6: ProductService.create keeps the opening quantity on products.stock_quantity only (no
 * warehouse_stock row). WarehouseService.stockRows and StockService.ensureSeeded put such
 * unseeded stock in whichever warehouse is default AT THAT MOMENT.
 * <p>
 * Scenario: 100 opening units while A is default; empty B becomes default before any movement.
 * Correct behaviour: the 100 units stay in A (inventory shows A=100, B=0) and a bill
 * dispatched from B is refused for insufficient stock.
 */
class Astra6DefaultChangeMovesOpeningStockTest extends AstraTestBase {

    private Map<Long, Integer> inventoryRows(long productId) throws Exception {
        MvcResult r = call(owner, firmA, get("/api/v1/inventory/warehouse-stock").param("productIds", String.valueOf(productId)));
        assertStatus(r, 200);
        Map<Long, Integer> out = new HashMap<>();
        for (JsonNode row : body(r)) {
            if (row.path("productId").asLong() == productId) out.put(row.path("warehouseId").asLong(), row.path("quantity").asInt());
        }
        return out;
    }

    @Test
    void makingAnEmptyWarehouseDefaultDoesNotMoveOpeningStockIntoIt() throws Exception {
        long whA = defaultWarehouseId(firmA);
        long product = product(firmA, "Opening Dal", 20, 100);
        Map<Long, Integer> rowsAfterCreate = stockByWarehouse(product);
        Map<Long, Integer> shownWhileADefault = inventoryRows(product);

        long whB = warehouse(firmA, "Empty B", true); // B (empty) becomes the default
        assertThat(defaultWarehouseId(firmA)).isEqualTo(whB);
        Map<Long, Integer> shownAfterSwitch = inventoryRows(product);

        // Dispatch 10 from B, which never received anything.
        var customer = newCustomer(firmA, "B Cust");
        MvcResult bill = call(owner, firmA, post("/api/v1/bills"), Map.of("customerId", customer.getId(),
                "paidAmount", 0, "warehouseId", whB, "items", List.of(Map.of("productId", product, "quantity", 10))));

        log("AS-6", "A=" + whA + " B=" + whB + "; warehouse_stock rows right after create=" + rowsAfterCreate
                + " (products.stock_quantity=100)");
        log("AS-6", "inventory while A default=" + shownWhileADefault + "; after B made default=" + shownAfterSwitch);
        log("AS-6", "bill of 10 dispatched from B -> HTTP " + status(bill)
                + (status(bill) == 201 ? "" : " " + bill.getResponse().getContentAsString())
                + "; warehouse_stock now=" + stockByWarehouse(product));

        assertThat(shownAfterSwitch.getOrDefault(whA, 0)).as("units shown in A after B became default").isEqualTo(100);
        assertThat(shownAfterSwitch.getOrDefault(whB, 0)).as("units shown in B (never received any)").isZero();
        assertThat(status(bill)).as("bill dispatched from empty B (insufficient stock is 409)").isEqualTo(409);
    }
}
