package com.server.astra;

import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.core.type.TypeReference;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

/**
 * The firm's own Products columns read from a supplier's bill (owner, 22 Nov 2026): every value the bill
 * has is saved onto the product, new or existing, so the latest bill updates it; a column the bill hasn't
 * got keeps the product's own; a value that doesn't fit its column is dropped; keys that aren't the
 * firm's own Products columns (another firm's) are never used.
 */
class BillOwnColumnsTest extends AstraTestBase {

    private void columns() throws Exception {
        // Firm A: Batch no. (c1, text) and Expiry (c2, date).
        MvcResult a = call(owner, firmA, put("/api/v1/columns/products"), List.of(
                Map.of("name", "Batch no.", "kind", "text"),
                Map.of("name", "Expiry", "kind", "date")));
        assertStatus(a, 200);
        // Firm B: three columns of its own, so it has a c3 firm A hasn't.
        MvcResult b = call(owner, firmB, put("/api/v1/columns/products"), List.of(
                Map.of("name", "Rack", "kind", "text"),
                Map.of("name", "Shelf", "kind", "number"),
                Map.of("name", "Godown row", "kind", "text")));
        assertStatus(b, 200);
    }

    private Map<String, String> extra(long productId) throws Exception {
        String s = jdbc.queryForObject("SELECT extra FROM products WHERE id = ?", String.class, productId);
        if (s == null) return Map.of();
        return json.readValue(s, new TypeReference<Map<String, String>>() {});
    }

    private MvcResult buy(long supplier, List<Map<String, Object>> lines) throws Exception {
        Map<String, Object> req = new HashMap<>();
        req.put("supplierId", supplier);
        req.put("items", lines);
        req.put("paidAmount", 0);
        return call(owner, firmA, post("/api/v1/purchases"), req);
    }

    private static Map<String, Object> line(long productId, Map<String, String> extra) {
        Map<String, Object> l = new HashMap<>();
        l.put("productId", productId);
        l.put("quantity", 5);
        l.put("costPrice", 60);
        l.put("mrp", 121);
        l.put("extra", extra);
        return l;
    }

    @Test
    void ownColumnsReadFromABillAreSavedOnNewAndExistingProducts() throws Exception {
        columns();
        long cerelac = product(firmA, "Cerelac 1", 100, 0, Map.of("mrp", 121,
                "extra", Map.of("c1", "OLD-1", "c2", "2026-12-31")));
        long supplier = supplier(firmA, "Nestle Agency");

        Map<String, Object> fresh = new HashMap<>();
        fresh.put("newProduct", Map.of("name", "Lactogen 2", "unit", "PC", "sellingPrice", 100));
        fresh.put("quantity", 5);
        fresh.put("costPrice", 60);
        fresh.put("mrp", 121);
        fresh.put("extra", Map.of("c1", "N-77", "c2", "08/27", "c3", "from firm B"));

        // The bill has a batch for Cerelac but no expiry.
        MvcResult r = buy(supplier, List.of(line(cerelac, Map.of("c1", "4521KX")), fresh));
        assertStatus(r, 201);

        assertThat(extra(cerelac)).as("the bill's batch replaces the old one; the expiry it hasn't got stays")
                .containsEntry("c1", "4521KX").containsEntry("c2", "2026-12-31");
        long lactogen = jdbc.queryForObject("SELECT id FROM products WHERE shop_id = ? AND name = 'Lactogen 2'",
                Long.class, firmA.getId());
        assertThat(extra(lactogen)).as("a new product gets the bill's values; firm B's c3 is never used")
                .containsEntry("c1", "N-77").containsEntry("c2", "2027-08-31").doesNotContainKey("c3");
    }

    @Test
    void aBillsChangesToOwnColumnsAreInTheProductsHistory() throws Exception {
        columns();
        long cerelac = product(firmA, "Cerelac 1", 100, 0, Map.of("mrp", 121,
                "extra", Map.of("c1", "OLD-1", "c2", "2026-12-31")));
        long supplier = supplier(firmA, "Nestle Agency");
        assertStatus(buy(supplier, List.of(line(cerelac, Map.of("c1", "4521KX", "c2", "2026-12-31")))), 201);
        assertThat(ImportOwnColumnsTest.history(jdbc, json, firmA.getId(), "PRODUCT_EDITED", cerelac))
                .as("only what the bill changed, by the column's name")
                .anySatisfy(c -> assertThat(c).containsEntry("Batch no.", "OLD-1 → 4521KX").doesNotContainKey("Expiry"));
    }

    @Test
    void anEmptyOrWrongValueNeverWipesAndANewerBillUpdates() throws Exception {
        columns();
        long cerelac = product(firmA, "Cerelac 1", 100, 0, Map.of("mrp", 121,
                "extra", Map.of("c1", "OLD-1", "c2", "2026-12-31")));
        long supplier = supplier(firmA, "Nestle Agency");

        // Empty batch, an expiry that isn't a date: both dropped, the purchase still goes through.
        MvcResult r = buy(supplier, List.of(line(cerelac, Map.of("c1", "  ", "c2", "soon"))));
        assertStatus(r, 201);
        assertThat(extra(cerelac)).containsEntry("c1", "OLD-1").containsEntry("c2", "2026-12-31");

        // A newer bill with an expiry updates it.
        r = buy(supplier, List.of(line(cerelac, Map.of("c2", "15/01/2028"))));
        assertStatus(r, 201);
        assertThat(extra(cerelac)).containsEntry("c1", "OLD-1").containsEntry("c2", "2028-01-15");
    }

    @Test
    void aBillWithNoValuesLeavesTheProductAsItWas() throws Exception {
        columns();
        long cerelac = product(firmA, "Cerelac 1", 100, 0, Map.of("mrp", 121, "extra", Map.of("c1", "OLD-1")));
        long supplier = supplier(firmA, "Nestle Agency");
        MvcResult r = buy(supplier, List.of(line(cerelac, Map.of())));
        assertStatus(r, 201);
        assertThat(extra(cerelac)).containsExactlyEntriesOf(Map.of("c1", "OLD-1"));
    }
}
