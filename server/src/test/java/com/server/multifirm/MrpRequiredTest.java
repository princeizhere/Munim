package com.server.multifirm;

import com.server.importing.ImportTarget;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * Owner, 13 Nov 2026: "when we don't get any product's MRP, let the user add its MRP; only then can
 * he import the product or update the inventory." Every product a supplier's bill (Update Inventory)
 * or a products import brings in ends up with an MRP: read, typed, or its own in Munim.
 */
class MrpRequiredTest extends VerifyFixtures {

    private MvcResult purchase(long supplier, List<Map<String, Object>> items) throws Exception {
        Map<String, Object> req = new HashMap<>();
        req.put("supplierId", supplier);
        req.put("items", items);
        req.put("paidAmount", 0);
        return call(owner, firmA, post("/api/v1/purchases"), req);
    }

    private static Map<String, Object> line(long productId, Object mrp) {
        Map<String, Object> m = new HashMap<>(Map.of("productId", productId, "quantity", 2, "costPrice", 10));
        if (mrp != null) m.put("mrp", mrp);
        return m;
    }

    private static Map<String, Object> made(String name, Object mrp) {
        Map<String, Object> m = new HashMap<>(Map.of("newProduct", Map.of("name", name, "unit", "PCS", "sellingPrice", 9), "quantity", 3, "costPrice", 8));
        if (mrp != null) m.put("mrp", mrp);
        return m;
    }

    private BigDecimal mrpOf(long productId) {
        return jdbc.queryForObject("SELECT mrp FROM products WHERE id = ?", BigDecimal.class, productId);
    }

    @Test
    void aBillLine_needsAnMrp_readTypedOrItsProductsOwn() throws Exception {
        long sugar = product(firmA, "Sugar", 50, 0, null);
        long supplier = supplier(firmA, "Mrp Supplier");
        String sugarName = jdbc.queryForObject("SELECT name FROM products WHERE id = ?", String.class, sugar);
        String maggi = "Maggi " + run;

        // Neither the product nor the line has one: refused, both named, nothing saved.
        MvcResult none = purchase(supplier, List.of(line(sugar, null), made(maggi, null)));
        assertStatus(none, 400);
        assertThat(body(none).path("error").asString()).isEqualTo("Type the MRP for " + sugarName + ", " + maggi + " to save.");
        assertThat(stock(sugar)).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM products WHERE shop_id = ? AND name = ?", Integer.class,
                firmA.getId(), maggi)).as("the new product isn't made").isZero();

        // 0 is no MRP.
        assertStatus(purchase(supplier, List.of(line(sugar, 0))), 400);

        // Typed: saved, and the products keep it.
        assertStatus(purchase(supplier, List.of(line(sugar, 45), made(maggi, 14))), 201);
        assertThat(mrpOf(sugar)).isEqualByComparingTo("45");
        assertThat(jdbc.queryForObject("SELECT mrp FROM products WHERE shop_id = ? AND name = ?", BigDecimal.class,
                firmA.getId(), maggi)).isEqualByComparingTo("14");

        // Its own in Munim: a blank box passes, and never clears it.
        assertStatus(purchase(supplier, List.of(line(sugar, null))), 201);
        assertThat(mrpOf(sugar)).isEqualByComparingTo("45");
    }

    @Test
    void aProductsImport_needsAnMrpForEveryKeptRow_andCanBeStartedAgainWithItTyped() throws Exception {
        String csv = "Item name,Unit,Sale price,Cost price,Opening qty,MRP\n"
                + "Parle-G " + run + ",PC,10,8.50,120,12\n"
                + "Tata Salt " + run + ",PKT,28,24,60,\n";
        MvcResult read = mvc.perform(multipart("/api/v1/imports/read")
                .file(new MockMultipartFile("file", "items.csv", "text/csv", csv.getBytes(StandardCharsets.UTF_8)))
                .param("target", ImportTarget.PRODUCTS.name())
                .cookie(cookie(owner)).header("X-Shop-Id", firmA.getId())).andReturn();
        assertStatus(read, 200);
        JsonNode preview = body(read).path("preview");
        String id = body(read).path("uploadId").asString();
        int saltRow = -1;
        for (JsonNode r : preview.path("rows")) {
            if (r.path("values").path("name").asString().startsWith("Tata Salt")) saltRow = r.path("row").asInt();
        }
        assertThat(saltRow).isNotNegative();

        MvcResult refused = call(owner, firmA, post("/api/v1/imports/" + id + "/start"), new LinkedHashMap<>());
        assertStatus(refused, 400);
        assertThat(body(refused).path("error").asString()).isEqualTo("Type the MRP for Tata Salt " + run + " to save.");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM products WHERE shop_id = ?", Integer.class, firmA.getId()))
                .as("nothing saved").isZero();

        // The same upload, with the MRP typed in the review: imported.
        Map<String, Object> typed = new LinkedHashMap<>();
        typed.put("fixedRows", List.of(Map.of("row", saltRow, "values", Map.of("mrp", "30"))));
        MvcResult ok = call(owner, firmA, post("/api/v1/imports/" + id + "/start"), typed);
        assertStatus(ok, 201);
        assertThat(body(ok).path("imported").asInt()).isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT mrp FROM products WHERE shop_id = ? AND name = ?", BigDecimal.class,
                firmA.getId(), "Tata Salt " + run)).isEqualByComparingTo("30");
    }

    @Test
    void aBigFileWithoutMrps_listsEveryRowToType_andCountsThemAll() throws Exception {
        // 30 products, no MRP column: past the review's first 20 rows, each is still sent to type
        // its MRP, and the file's count says 30 (owner, 13 Nov 2026: fix the file or type them).
        StringBuilder csv = new StringBuilder("Item name,Unit,Sale price\n");
        for (int i = 1; i <= 30; i++) csv.append("Item ").append(i).append(' ').append(run).append(",PC,10\n");
        MvcResult read = mvc.perform(multipart("/api/v1/imports/read")
                .file(new MockMultipartFile("file", "items.csv", "text/csv", csv.toString().getBytes(StandardCharsets.UTF_8)))
                .param("target", ImportTarget.PRODUCTS.name())
                .cookie(cookie(owner)).header("X-Shop-Id", firmA.getId())).andReturn();
        assertStatus(read, 200);
        JsonNode preview = body(read).path("preview");
        assertThat(preview.path("mrpMissing").asInt()).isEqualTo(30);
        assertThat(preview.path("rows").size()).as("all 30 sent, not only the first 20").isEqualTo(30);
    }

    @Test
    void aRowLeftOut_needsNoMrp() throws Exception {
        String csv = "Item name,Unit,Sale price,Cost price,MRP\n"
                + "Bourbon " + run + ",PC,30,25,35\n"
                + "Loose Rice " + run + ",KG,50,40,\n";
        MvcResult read = mvc.perform(multipart("/api/v1/imports/read")
                .file(new MockMultipartFile("file", "items.csv", "text/csv", csv.getBytes(StandardCharsets.UTF_8)))
                .param("target", ImportTarget.PRODUCTS.name())
                .cookie(cookie(owner)).header("X-Shop-Id", firmA.getId())).andReturn();
        assertStatus(read, 200);
        int riceRow = -1;
        for (JsonNode r : body(read).path("preview").path("rows")) {
            if (r.path("values").path("name").asString().startsWith("Loose Rice")) riceRow = r.path("row").asInt();
        }
        Map<String, Object> req = new LinkedHashMap<>();
        req.put("excludedRows", List.of(riceRow));
        MvcResult ok = call(owner, firmA, post("/api/v1/imports/" + body(read).path("uploadId").asString() + "/start"), req);
        assertStatus(ok, 201);
        assertThat(body(ok).path("imported").asInt()).isEqualTo(1);
    }
}
