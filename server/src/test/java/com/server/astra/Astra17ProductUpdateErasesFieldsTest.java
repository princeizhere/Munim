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
 * AS-17 (server half): ProductService.update assigns barcode, company and wholesalePrice from
 * the request unconditionally (lines 125-128), so a PUT that leaves them out sets them to null.
 * The PUT body here is exactly what InventoryPage's edit form sends (openEditModal +
 * handleSaveProduct): name, sellingPrice, costPrice, stockQuantity, unit, categoryId,
 * lowStockThreshold, supplierIds.
 * <p>
 * Correct behaviour: fields the request leaves out are kept.
 */
class Astra17ProductUpdateErasesFieldsTest extends AstraTestBase {

    @Test
    void aPutThatLeavesOutCompanyBarcodeAndWholesalePriceKeepsThem() throws Exception {
        long id = product(firmA, "Maggi 70g", new BigDecimal("14"), 10, Map.of(
                "company", "Nestlé", "barcode", "8901058000017", "wholesalePrice", new BigDecimal("12.50"),
                "costPrice", new BigDecimal("11")));
        JsonNode before = body(call(owner, firmA, get("/api/v1/products/" + id)));

        Map<String, Object> edit = new HashMap<>();   // InventoryPage's payload: price change only
        edit.put("name", "Maggi 70g");
        edit.put("sellingPrice", new BigDecimal("15"));
        edit.put("costPrice", new BigDecimal("11"));
        edit.put("stockQuantity", 10);
        edit.put("unit", "piece");
        edit.put("lowStockThreshold", 10);
        edit.put("supplierIds", List.of());
        MvcResult r = call(owner, firmA, put("/api/v1/products/" + id), edit);
        assertStatus(r, 200);
        JsonNode after = body(call(owner, firmA, get("/api/v1/products/" + id)));

        log("AS-17", "before: company=" + before.path("company") + " barcode=" + before.path("barcode")
                + " wholesalePrice=" + before.path("wholesalePrice") + " sellingPrice=" + before.path("sellingPrice"));
        log("AS-17", "PUT (Inventory edit payload, no company/barcode/wholesalePrice) -> HTTP " + status(r));
        log("AS-17", "after:  company=" + after.path("company") + " barcode=" + after.path("barcode")
                + " wholesalePrice=" + after.path("wholesalePrice") + " sellingPrice=" + after.path("sellingPrice"));

        assertThat(after.path("sellingPrice").decimalValue()).isEqualByComparingTo("15");
        assertThat(after.path("company").asString(null)).as("company").isEqualTo("Nestlé");
        assertThat(after.path("barcode").asString(null)).as("barcode").isEqualTo("8901058000017");
        assertThat(after.path("wholesalePrice").isNull() ? null : after.path("wholesalePrice").decimalValue())
                .as("wholesalePrice").isEqualByComparingTo("12.50");
    }
}
