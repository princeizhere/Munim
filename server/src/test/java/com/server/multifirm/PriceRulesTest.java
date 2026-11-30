package com.server.multifirm;

import com.server.importing.ImportTarget;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MvcResult;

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
 * Owner, 14 Nov 2026: a products import or Update Inventory never leaves a product without a sale
 * price, and no sale or cost price is above the MRP per piece (MRP × pack for a line in cases).
 */
class PriceRulesTest extends VerifyFixtures {

    private MvcResult purchase(long supplier, List<Map<String, Object>> items) throws Exception {
        Map<String, Object> req = new HashMap<>();
        req.put("supplierId", supplier);
        req.put("items", items);
        req.put("paidAmount", 0);
        return call(owner, firmA, post("/api/v1/purchases"), req);
    }

    private static Map<String, Object> made(String name, Object selling, Object cost, Object mrp, Integer pack) {
        Map<String, Object> np = new HashMap<>(Map.of("name", name, "unit", "PCS"));
        if (selling != null) np.put("sellingPrice", selling);
        Map<String, Object> m = new HashMap<>(Map.of("newProduct", np, "quantity", 2, "costPrice", cost, "mrp", mrp));
        if (pack != null) m.put("pack", pack);
        return m;
    }

    private MvcResult startImport(String csv) throws Exception {
        MvcResult read = mvc.perform(multipart("/api/v1/imports/read")
                .file(new MockMultipartFile("file", "items.csv", "text/csv", csv.getBytes(StandardCharsets.UTF_8)))
                .param("target", ImportTarget.PRODUCTS.name())
                .cookie(cookie(owner)).header("X-Shop-Id", firmA.getId())).andReturn();
        assertStatus(read, 200);
        return call(owner, firmA, post("/api/v1/imports/" + body(read).path("uploadId").asString() + "/start"), new LinkedHashMap<>());
    }

    private int productsIn(String name) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM products WHERE shop_id = ? AND name = ?", Integer.class, firmA.getId(), name);
    }

    @Test
    void aPurchase_withoutASalePrice_isRefused() throws Exception {
        long supplier = supplier(firmA, "Price Supplier");
        String maggi = "Maggi " + run, sugar = "Sugar " + run;
        MvcResult none = purchase(supplier, List.of(made(maggi, null, 10, 14, null), made(sugar, null, 40, 50, null)));
        assertStatus(none, 400);
        assertThat(body(none).path("error").asString()).isEqualTo("Type the sale price for " + maggi + ", " + sugar + " to save.");
        assertThat(productsIn(maggi)).as("nothing saved").isZero();
    }

    @Test
    void aPurchase_aboveTheMrp_withNoPack_isRefused() throws Exception {
        long supplier = supplier(firmA, "Price Supplier");
        String maggi = "Maggi " + run, cerelac = "Cerelac " + run;
        MvcResult sale = purchase(supplier, List.of(made(maggi, 15, 10, 14, null), made(cerelac, 300, 200, 280, null)));
        assertStatus(sale, 400);
        assertThat(body(sale).path("error").asString()).isEqualTo("The sale price is above the MRP for " + maggi + ", " + cerelac + ". Check them.");

        MvcResult cost = purchase(supplier, List.of(made(maggi, 12, 15, 14, null)));
        assertStatus(cost, 400);
        assertThat(body(cost).path("error").asString()).isEqualTo("The cost price is above the MRP for " + maggi + ". Check them.");
        assertThat(productsIn(maggi)).as("nothing saved").isZero();
    }

    @Test
    void aPurchaseInCases_isCheckedAgainstMrpTimesPack() throws Exception {
        long supplier = supplier(firmA, "Price Supplier");
        String cerelac = "Cerelac " + run;
        // CS of 24 at 5,871.60 a case, MRP 280 a piece: 5,871.60 ≤ 280 × 24 = 6,720.
        MvcResult ok = purchase(supplier, List.of(made(cerelac, 270, new BigDecimal("5871.60"), 280, 24)));
        assertStatus(ok, 201);
        assertThat(productsIn(cerelac)).isOne();
        // The same line with no pack: above the MRP.
        MvcResult refused = purchase(supplier, List.of(made("Cerelac B " + run, 270, new BigDecimal("5871.60"), 280, null)));
        assertStatus(refused, 400);
        assertThat(body(refused).path("error").asString()).startsWith("The cost price is above the MRP for ");
    }

    @Test
    void aPurchase_atOrUnderTheMrp_isSaved() throws Exception {
        long supplier = supplier(firmA, "Price Supplier");
        long sugar = product(firmA, "Sugar", 45, 0, null);
        Map<String, Object> existing = new HashMap<>(Map.of("productId", sugar, "quantity", 2, "costPrice", 40, "mrp", 45, "sellingPrice", 45));
        MvcResult ok = purchase(supplier, List.of(made("Maggi " + run, 14, 14, 14, null), existing));
        assertStatus(ok, 201);
        assertThat(stock(sugar)).isEqualTo(2);
    }

    @Test
    void aProductsImport_withoutASalePrice_isRefused() throws Exception {
        MvcResult refused = startImport("Item name,Unit,Sale price,Cost price,MRP\n"
                + "Parle-G " + run + ",PC,10,8.50,12\n"
                + "Tata Salt " + run + ",PKT,,24,30\n");
        assertStatus(refused, 400);
        assertThat(body(refused).path("error").asString()).isEqualTo("Type the sale price for Tata Salt " + run + " to save.");
        assertThat(productsIn("Parle-G " + run)).as("nothing saved").isZero();
    }

    @Test
    void aProductsImport_aboveTheMrp_isRefused() throws Exception {
        MvcResult sale = startImport("Item name,Unit,Sale price,Cost price,MRP\n"
                + "Maggi " + run + ",PC,15,10,14\n"
                + "Cerelac " + run + ",PC,300,250,280\n");
        assertStatus(sale, 400);
        assertThat(body(sale).path("error").asString())
                .isEqualTo("The sale price is above the MRP for Maggi " + run + ", Cerelac " + run + ". Check them.");

        MvcResult cost = startImport("Item name,Unit,Sale price,Cost price,MRP\n"
                + "Bourbon " + run + ",PC,30,36,35\n");
        assertStatus(cost, 400);
        assertThat(body(cost).path("error").asString()).isEqualTo("The cost price is above the MRP for Bourbon " + run + ". Check them.");
    }

    @Test
    void aProductsImport_atOrUnderTheMrp_isSaved() throws Exception {
        MvcResult ok = startImport("Item name,Unit,Sale price,Cost price,MRP\n"
                + "Bourbon " + run + ",PC,35,35,35\n"
                + "Rice " + run + ",KG,50,40,60\n");
        assertStatus(ok, 201);
        assertThat(body(ok).path("imported").asInt()).isEqualTo(2);
    }
}
