package com.server.astra;

import tools.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MvcResult;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

/**
 * AS-19 (server half): ProductRequest has stockQuantity, but ProductService.update
 * (lines 109-153) never reads it. A PUT with a new stock answers 200 and changes nothing.
 * <p>
 * Correct behaviour: a stock change in a product update is either applied or refused
 * (4xx), never accepted with 200 and dropped.
 */
class Astra19StockQuantityEditIgnoredTest extends AstraTestBase {

    @Test
    void aStockChangeInAProductUpdateIsNotSilentlyDropped() throws Exception {
        long id = product(firmA, "Poha 1kg", new BigDecimal("60"), 10);

        Map<String, Object> edit = new HashMap<>();   // InventoryPage's payload with stock 10 -> 20
        edit.put("name", "Poha 1kg");
        edit.put("sellingPrice", new BigDecimal("60"));
        edit.put("costPrice", 0);
        edit.put("stockQuantity", 20);
        edit.put("unit", "piece");
        edit.put("lowStockThreshold", 10);
        edit.put("supplierIds", List.of());
        MvcResult r = call(owner, firmA, put("/api/v1/products/" + id), edit);
        JsonNode reply = body(r);
        JsonNode after = body(call(owner, firmA, get("/api/v1/products/" + id)));

        log("AS-19", "PUT stockQuantity 10 -> 20: HTTP " + status(r) + ", reply stockQuantity=" + reply.path("stockQuantity")
                + ", stored stock=" + stock(id) + ", GET stockQuantity=" + after.path("stockQuantity")
                + ", warehouse rows=" + stockByWarehouse(id));

        if (status(r) == 200) {
            assertThat(stock(id)).as("stock after a 200 that asked for 20").isEqualTo(20);
        } else {
            assertThat(status(r)).as("refusal status").isBetween(400, 499);
        }
    }
}
