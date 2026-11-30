package com.server.astra;

import com.server.model.FirmRole;
import com.server.model.User;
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
 * Update Inventory from Bill (owner, 3 Nov 2026): a bill line the firm has no product for makes
 * the product with the purchase: found on the bill, add stock; not found, make the product.
 */
class PurchaseNewProductsTest extends AstraTestBase {

    /** Each line has an MRP (cost x 2 + 1): since 13 Nov 2026 a bill's products need one. A test that's about the MRP puts its own. */
    private static Map<String, Object> existing(long productId, int qty, int cost) {
        return Map.of("productId", productId, "quantity", qty, "costPrice", cost, "mrp", cost * 2 + 1);
    }

    private static Map<String, Object> made(String name, String unit, Integer selling, int qty, int cost) {
        Map<String, Object> np = new HashMap<>();
        np.put("name", name);
        np.put("unit", unit);
        if (selling != null) np.put("sellingPrice", selling);
        return Map.of("newProduct", np, "quantity", qty, "costPrice", cost, "mrp", cost * 2 + 1);
    }

    private Map<String, Object> purchase(long supplier, List<Map<String, Object>> items, String requestId) {
        Map<String, Object> req = new HashMap<>();
        req.put("supplierId", supplier);
        req.put("items", items);
        req.put("paidAmount", 0);
        if (requestId != null) req.put("clientRequestId", requestId);
        return req;
    }

    private int productCount(long shopId) {
        return jdbc.queryForObject("SELECT count(*) FROM products WHERE shop_id = ?", Integer.class, shopId);
    }

    private long productId(long shopId, String name) {
        return jdbc.queryForObject("SELECT id FROM products WHERE shop_id = ? AND name = ?", Long.class, shopId, name);
    }

    private int activity(long shopId, String action) throws Exception {
        int n = 0;
        // The log may be written just after the reply: give it a moment.
        for (int i = 0; i < 30; i++) {
            n = jdbc.queryForObject("SELECT count(*) FROM audit_log WHERE shop_id = ? AND action = ?", Integer.class, shopId, action);
            if (n > 0 && !"PRODUCT_CREATED".equals(action)) break;
            Thread.sleep(100);
        }
        return n;
    }

    @Test
    void twoExistingAndThreeNewLinesMakeThreeProductsAndARetryMakesNothingMore() throws Exception {
        long sugar = product(firmA, "Sugar", 50, 0);
        long salt = product(firmA, "Salt", 20, 0);
        long supplier = supplier(firmA, "Pipes Supplier");
        long home = defaultWarehouseId(firmA);
        int before = productCount(firmA.getId());
        int productLogsBefore = activity(firmA.getId(), "PRODUCT_CREATED");

        Map<String, Object> body = purchase(supplier, List.of(
                existing(sugar, 10, 40),
                existing(salt, 5, 15),
                made("PLASTO PVC TEE 110MM", "PCS", 120, 12, 85),
                made("PLASTO  PVC BEND 90", "Bag of 50 kg", 140, 3, 100),
                made("Solvent Cement 250ml", "", 150, 2, 120)), "newprod-" + run);

        MvcResult first = call(owner, firmA, post("/api/v1/purchases"), body);
        assertStatus(first, 201);
        MvcResult retry = call(owner, firmA, post("/api/v1/purchases"), body);
        assertThat(status(retry)).isIn(200, 201);
        assertThat(body(retry).path("id").asLong()).isEqualTo(body(first).path("id").asLong());

        assertThat(productCount(firmA.getId())).as("3 new products, once").isEqualTo(before + 3);
        long tee = productId(firmA.getId(), "PLASTO PVC TEE 110MM");
        long bend = productId(firmA.getId(), "PLASTO PVC BEND 90");   // spaces run together
        long cement = productId(firmA.getId(), "Solvent Cement 250ml");

        assertThat(stock(sugar)).isEqualTo(10);
        assertThat(stock(salt)).isEqualTo(5);
        assertThat(stock(tee)).isEqualTo(12);
        assertThat(stock(bend)).isEqualTo(3);
        assertThat(stock(cement)).isEqualTo(2);
        assertThat(stockByWarehouse(tee)).containsEntry(home, 12);
        assertThat(stockByWarehouse(cement)).containsEntry(home, 2);

        Map<String, Object> teeRow = jdbc.queryForMap(
                "SELECT unit, cost_price, selling_price, is_incomplete FROM products WHERE id = ?", tee);
        assertThat(teeRow.get("unit")).isEqualTo("PCS");
        assertThat((BigDecimal) teeRow.get("cost_price")).isEqualByComparingTo("85");
        // Since 14 Nov 2026 a bill's new product needs its sale price (owner), so none is made incomplete.
        assertThat((BigDecimal) teeRow.get("selling_price")).isEqualByComparingTo("120");
        assertThat(teeRow.get("is_incomplete")).isEqualTo(false);
        Map<String, Object> bendRow = jdbc.queryForMap(
                "SELECT unit, selling_price, is_incomplete FROM products WHERE id = ?", bend);
        assertThat(bendRow.get("unit")).isEqualTo("Bag of 50 kg");
        assertThat((BigDecimal) bendRow.get("selling_price")).isEqualByComparingTo("140");
        assertThat(bendRow.get("is_incomplete")).isEqualTo(false);
        assertThat(jdbc.queryForObject("SELECT unit FROM products WHERE id = ?", String.class, cement)).isEqualTo("PC");

        // Due: 400 + 75 + 1020 + 300 + 240 = 2035, once; the purchase is dated today.
        assertThat(supplierDue(supplier)).isEqualByComparingTo("2035");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM purchases WHERE supplier_id = ?", Integer.class, supplier)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT purchased_at > now() - interval '10 minutes' FROM purchases WHERE supplier_id = ?",
                Boolean.class, supplier)).isTrue();

        assertThat(activity(firmA.getId(), "PURCHASE_CREATED")).isEqualTo(1);
        assertThat(activity(firmA.getId(), "PRODUCT_CREATED") - productLogsBefore).as("one log per product made").isEqualTo(3);
    }

    @Test
    void aProductOfThatNameMadeMeanwhileIsUsedAndTheSameNameTwiceMakesOne() throws Exception {
        long supplier = supplier(firmA, "Pipes Supplier");
        // Made by someone else between reading the bill and saving it (any capitals, extra spaces).
        long meanwhile = product(firmA, "PVC Elbow 110mm", 30, 4);
        int before = productCount(firmA.getId());

        MvcResult r = call(owner, firmA, post("/api/v1/purchases"), purchase(supplier, List.of(
                made("  pvc elbow   110MM ", "PCS", 30, 6, 25),
                made("Ball Valve 1in", "PCS", 250, 2, 200),
                made("BALL VALVE 1IN", "PCS", 250, 3, 200)), null));
        assertStatus(r, 201);

        assertThat(productCount(firmA.getId())).as("only the ball valve is new, once").isEqualTo(before + 1);
        assertThat(stock(meanwhile)).isEqualTo(10);
        assertThat(stock(productId(firmA.getId(), "Ball Valve 1in"))).isEqualTo(5);
    }

    @Test
    void aRoleThatCannotManageProductsIsRefusedAndNothingIsSaved() throws Exception {
        long supplier = supplier(firmA, "Pipes Supplier");
        long sugar = product(firmA, "Sugar", 50, 0);
        User stockManager = user("stock", User.Role.INVENTORY_MANAGER, owner);
        member(firmA, stockManager, FirmRole.INVENTORY_MANAGER);
        int before = productCount(firmA.getId());

        List<Map<String, Object>> items = new ArrayList<>();
        items.add(existing(sugar, 4, 40));
        items.add(made("Brand New Pipe", "PCS", 100, 2, 90));
        MvcResult refused = call(stockManager, firmA, post("/api/v1/purchases"), purchase(supplier, items, null));
        assertThat(status(refused)).isEqualTo(403);
        assertThat(refused.getResponse().getContentAsString()).contains("Owner or a Manager");
        assertThat(productCount(firmA.getId())).isEqualTo(before);
        assertThat(stock(sugar)).isZero();
        assertThat(supplierDue(supplier)).isEqualByComparingTo("0");

        // Their purchases of products the firm has still go through.
        MvcResult ok = call(stockManager, firmA, post("/api/v1/purchases"), purchase(supplier, List.of(existing(sugar, 4, 40)), null));
        assertStatus(ok, 201);
        assertThat(stock(sugar)).isEqualTo(4);
    }

    @Test
    void aLineWithBothOrNeitherIsRefused() throws Exception {
        long supplier = supplier(firmA, "Pipes Supplier");
        long sugar = product(firmA, "Sugar", 50, 0);
        Map<String, Object> both = new HashMap<>(made("Thing", "PCS", 12, 1, 10));
        both.put("productId", sugar);
        MvcResult r1 = call(owner, firmA, post("/api/v1/purchases"), purchase(supplier, List.of(both), null));
        assertThat(status(r1)).isEqualTo(400);
        MvcResult r2 = call(owner, firmA, post("/api/v1/purchases"),
                purchase(supplier, List.of(Map.of("quantity", 1, "costPrice", 10)), null));
        assertThat(status(r2)).isEqualTo(400);
    }

    @Test
    void aLinesMrpIsSetOnANewProductAndOnAnExistingOneWhoseMrpDiffers() throws Exception {
        long supplier = supplier(firmA, "Pipes Supplier");
        long elbow = product(firmA, "PLASTO PVC ELBOW 110MM", 80, 0);
        long salt = product(firmA, "Salt", 20, 0);
        jdbc.update("UPDATE products SET mrp = 25 WHERE id = ?", salt);
        int editsBefore = activity(firmA.getId(), "PRODUCT_EDITED");

        Map<String, Object> elbowLine = new HashMap<>(existing(elbow, 60, 52));
        elbowLine.put("mrp", 105);
        Map<String, Object> saltLine = new HashMap<>(existing(salt, 5, 15));
        saltLine.put("mrp", 25);
        Map<String, Object> newLine = new HashMap<>(made("PLASTO PVC TEE 110MM", "PC", 90, 12, 75));
        newLine.put("mrp", 150.40);
        MvcResult r = call(owner, firmA, post("/api/v1/purchases"), purchase(supplier, List.of(elbowLine, saltLine, newLine), null));
        assertStatus(r, 201);

        assertThat(jdbc.queryForObject("SELECT mrp FROM products WHERE id = ?", BigDecimal.class, elbow)).isEqualByComparingTo("105");
        assertThat(jdbc.queryForObject("SELECT mrp FROM products WHERE id = ?", BigDecimal.class, salt)).as("same MRP: left").isEqualByComparingTo("25");
        assertThat(jdbc.queryForObject("SELECT mrp FROM products WHERE id = ?", BigDecimal.class,
                productId(firmA.getId(), "PLASTO PVC TEE 110MM"))).isEqualByComparingTo("150.40");
        assertThat(stock(elbow)).isEqualTo(60);
        assertThat(activity(firmA.getId(), "PRODUCT_EDITED")).as("the elbow's MRP change is logged").isEqualTo(editsBefore + 1);

        // A bad MRP is refused, and nothing is saved.
        Map<String, Object> bad = new HashMap<>(existing(elbow, 1, 52));
        bad.put("mrp", -5);
        assertThat(status(call(owner, firmA, post("/api/v1/purchases"), purchase(supplier, List.of(bad), null)))).isEqualTo(400);
        bad.put("mrp", new BigDecimal("12.345"));
        assertThat(status(call(owner, firmA, post("/api/v1/purchases"), purchase(supplier, List.of(bad), null)))).isEqualTo(400);
        assertThat(stock(elbow)).isEqualTo(60);
    }

    @Test
    void aRoleThatCannotChangePricesLeavesTheMrpAsItWas() throws Exception {
        long supplier = supplier(firmA, "Pipes Supplier");
        long sugar = product(firmA, "Sugar", 50, 0);
        jdbc.update("UPDATE products SET mrp = 60 WHERE id = ?", sugar);
        User stockManager = user("stockmrp", User.Role.INVENTORY_MANAGER, owner);
        member(firmA, stockManager, FirmRole.INVENTORY_MANAGER);
        Map<String, Object> line = new HashMap<>(existing(sugar, 4, 40));
        line.put("mrp", 70);
        assertStatus(call(stockManager, firmA, post("/api/v1/purchases"), purchase(supplier, List.of(line), null)), 201);
        assertThat(stock(sugar)).isEqualTo(4);
        assertThat(jdbc.queryForObject("SELECT mrp FROM products WHERE id = ?", BigDecimal.class, sugar)).isEqualByComparingTo("60");
    }
}
