package com.server.multifirm;

import com.server.model.Product;
import com.server.repository.ProductRepository;
import tools.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * The Inventory and Products pages and Take Order at a busy firm's size (long-term speed pass, 31 Oct
 * 2026): the stock list is paged, searched, filtered (category, godown, low stock) and ordered on the
 * server, with its cards from GET /inventory/summary; the Products list searches on the server and
 * looks products up by id; Take Order's products come a page at a time.
 */
class InventoryListTest extends VerifyFixtures {

    @Autowired private ProductRepository products;

    private JsonNode read(String url, String... params) throws Exception {
        MockHttpServletRequestBuilder req = get(url);
        for (int i = 0; i < params.length; i += 2) req.param(params[i], params[i + 1]);
        MvcResult r = call(owner, firmA, req);
        assertStatus(r, 200);
        return body(r);
    }

    private static List<Long> ids(JsonNode page) {
        List<Long> out = new ArrayList<>();
        page.path("content").forEach(p -> out.add(p.path("id").asLong()));
        return out;
    }

    /** A product named "{@code name} <run>" (so the firm's list sorts them by {@code name}). */
    private long item(String name, int stock, int cost, int threshold, Long categoryId, String barcode, List<Long> suppliers)
            throws Exception {
        Map<String, Object> req = new HashMap<>();
        req.put("name", name + " " + run);
        req.put("sellingPrice", cost + 10);
        req.put("costPrice", cost);
        req.put("stockQuantity", stock);
        req.put("lowStockThreshold", threshold);
        if (categoryId != null) req.put("categoryId", categoryId);
        if (barcode != null) req.put("barcode", barcode);
        if (suppliers != null) req.put("supplierIds", suppliers);
        MvcResult r = call(owner, firmA, post("/api/v1/products"), req);
        assertStatus(r, 201);
        return body(r).path("id").asLong();
    }

    @Test
    void stockList_isPagedSearchedFilteredAndOrderedOnTheServer_withItsCards() throws Exception {
        long grains = category(firmA, "Grains");
        long oils = category(firmA, "Oils");
        long sup = supplier(firmA, "Atta Mill");
        long atta = item("Atta", 2, 30, 10, grains, "ATT-1", List.of(sup));   // low (2 ≤ 10), worth 60
        long besan = item("Besan", 50, 40, 10, grains, null, null);          // worth 2,000
        long canola = item("Canola Oil", 0, 100, 5, oils, "OIL-9", null);    // out of stock: low, worth 0
        long dal = item("Dal", 20, 80, 20, null, null, null);                // at its level: low, worth 1,600

        JsonNode first = read("/api/v1/inventory", "page", "0", "size", "2");
        assertThat(ids(first)).containsExactly(atta, besan);                 // A to Z
        assertThat(first.path("totalElements").asLong()).isEqualTo(4);
        assertThat(ids(read("/api/v1/inventory", "page", "1", "size", "2"))).containsExactly(canola, dal);
        // Each row has what the page shows and the edit form needs.
        JsonNode row = first.path("content").get(0);
        assertThat(row.path("categoryName").asString()).startsWith("Grains");
        assertThat(row.path("costPrice").decimalValue()).isEqualByComparingTo("30");
        assertThat(row.path("lowStockThreshold").decimalValue()).isEqualByComparingTo("10");
        assertThat(row.path("suppliers").get(0).path("id").asLong()).isEqualTo(sup);
        assertThat(row.has("warehouseQuantity")).as("only for one godown").isFalse();

        // Search: the name, barcode or category, any capitals; a typed % is itself.
        assertThat(ids(read("/api/v1/inventory", "q", "  BESAN "))).containsExactly(besan);
        assertThat(ids(read("/api/v1/inventory", "q", "oil-9"))).containsExactly(canola);
        assertThat(ids(read("/api/v1/inventory", "q", "grains"))).containsExactly(atta, besan);
        assertThat(ids(read("/api/v1/inventory", "q", "%"))).isEmpty();
        // Filters: a category, low stock (at or under the level, out of stock included), both.
        assertThat(ids(read("/api/v1/inventory", "categoryId", String.valueOf(oils)))).containsExactly(canola);
        assertThat(ids(read("/api/v1/inventory", "lowStock", "true"))).containsExactly(atta, canola, dal);
        assertThat(ids(read("/api/v1/inventory", "lowStock", "true", "categoryId", String.valueOf(grains)))).containsExactly(atta);
        // Orders: by stock (least first), by value at cost (most first), each with ties by name.
        assertThat(ids(read("/api/v1/inventory", "sort", "stock"))).containsExactly(canola, atta, dal, besan);
        assertThat(ids(read("/api/v1/inventory", "sort", "value", "desc", "true"))).containsExactly(besan, dal, atta, canola);
        assertThat(ids(read("/api/v1/inventory", "sort", "name", "desc", "true", "size", "1"))).containsExactly(dal);
        assertStatus(call(owner, firmA, get("/api/v1/inventory").param("sort", "price")), 400);

        // The cards, over every product: 4 products, 3 low, worth 3,660 at cost.
        JsonNode cards = read("/api/v1/inventory/summary");
        assertThat(cards.path("totalProducts").asLong()).isEqualTo(4);
        assertThat(cards.path("lowStockCount").asLong()).isEqualTo(3);
        assertThat(cards.path("valuation").decimalValue()).isEqualByComparingTo("3660");

        // Another firm sees none of it.
        MvcResult other = call(owner, firmB, get("/api/v1/inventory"));
        assertStatus(other, 200);
        assertThat(body(other).path("totalElements").asLong()).isZero();
        MvcResult otherCards = call(owner, firmB, get("/api/v1/inventory/summary"));
        assertThat(body(otherCards).path("totalProducts").asLong()).isZero();
    }

    @Test
    void stockList_givesEachProductsBigUnit_soItsStockCanBeShownInIt() throws Exception {
        // Owner, 22 Nov 2026: "Inventory shows Xpert Bar as 900 PC; it would show 5 CART".
        Map<String, Object> req = new HashMap<>();
        req.put("name", "Xpert Bar " + run);
        req.put("sellingPrice", 9);
        req.put("stockQuantity", 920);
        req.put("packUnit", "CART");
        req.put("packSize", 180);
        MvcResult made = call(owner, firmA, post("/api/v1/products"), req);
        assertStatus(made, 201);
        long xpert = body(made).path("id").asLong();
        long plain = item("Plain Item", 40, 5, 1, null, null, null);

        JsonNode page = read("/api/v1/inventory", "q", run, "size", "50");
        JsonNode xpertRow = null, plainRow = null;
        for (JsonNode p : page.path("content")) {
            if (p.path("id").asLong() == xpert) xpertRow = p;
            if (p.path("id").asLong() == plain) plainRow = p;
        }
        assertThat(xpertRow).isNotNull();
        assertThat(xpertRow.path("packUnit").asString()).isEqualTo("CART");
        assertThat(xpertRow.path("packSize").decimalValue()).isEqualByComparingTo("180");
        assertThat(xpertRow.path("stockQuantity").decimalValue()).isEqualByComparingTo("920");
        assertThat(plainRow).isNotNull();
        assertThat(plainRow.path("packUnit").isNull() || plainRow.path("packUnit").isMissingNode()).isTrue();
    }

    @Test
    void stockList_forOneGodown_givesItsStock_filtersAndOrdersByIt() throws Exception {
        long atta = item("Atta", 30, 10, 5, null, null, null);
        long besan = item("Besan", 8, 10, 5, null, null, null);
        long main = 0;
        for (JsonNode w : read("/api/v1/warehouses")) if (w.path("isDefault").asBoolean()) main = w.path("id").asLong();
        MvcResult made = call(owner, firmA, post("/api/v1/warehouses"), Map.of("name", "Back godown " + run));
        assertStatus(made, 201);
        long back = body(made).path("id").asLong();
        assertStatus(call(owner, firmA, post("/api/v1/inventory/transfer"), Map.of("fromWarehouseId", main, "toWarehouseId", back,
                "items", List.of(Map.of("productId", atta, "quantity", 26)))), 204);

        // The back godown: atta 26, besan none (0, and so low there).
        JsonNode inBack = read("/api/v1/inventory", "warehouseId", String.valueOf(back));
        assertThat(ids(inBack)).containsExactly(atta, besan);
        Map<Long, BigDecimal> here = new HashMap<>();
        inBack.path("content").forEach(p -> here.put(p.path("id").asLong(), p.path("warehouseQuantity").decimalValue()));
        assertThat(here.get(atta)).isEqualByComparingTo("26");
        assertThat(here.get(besan)).isEqualByComparingTo("0");
        assertThat(ids(read("/api/v1/inventory", "warehouseId", String.valueOf(back), "lowStock", "true"))).containsExactly(besan);
        // The default: what's left of atta (4, low), and all of besan, which never moved (8).
        assertThat(ids(read("/api/v1/inventory", "warehouseId", String.valueOf(main), "sort", "stock"))).containsExactly(atta, besan);
        assertThat(ids(read("/api/v1/inventory", "warehouseId", String.valueOf(main), "lowStock", "true"))).containsExactly(atta);
        assertThat(read("/api/v1/inventory", "warehouseId", String.valueOf(main), "q", "besan").path("content").get(0)
                .path("warehouseQuantity").decimalValue()).isEqualByComparingTo("8");
        // Totals for all godowns are unchanged by the move.
        assertThat(ids(read("/api/v1/inventory", "lowStock", "true"))).isEmpty();
        // Another firm's godown isn't found.
        assertStatus(call(owner, firmB, get("/api/v1/inventory").param("warehouseId", String.valueOf(back))), 404);
    }

    @Test
    void productsList_searchesOnTheServer_andLooksProductsUpById() throws Exception {
        long grains = category(firmA, "Grains");
        long atta = item("Atta", 5, 30, 10, grains, "ATT-1", null);
        long besan = item("Besan", 5, 40, 10, grains, null, null);
        long oil = item("Mustard Oil", 5, 100, 5, null, "OIL-9", null);
        long elsewhere = product(firmB, "Atta", 10, 1, null);

        assertThat(ids(read("/api/v1/products", "q", "ATTA"))).containsExactly(atta);
        assertThat(ids(read("/api/v1/products", "q", "oil-9"))).containsExactly(oil);
        assertThat(ids(read("/api/v1/products", "q", "grains"))).containsExactly(atta, besan);
        assertThat(ids(read("/api/v1/products", "q", run, "categoryId", String.valueOf(grains), "size", "1"))).containsExactly(atta);
        assertThat(read("/api/v1/products", "q", run, "size", "1").path("totalElements").asLong()).isEqualTo(3);
        assertThat(ids(read("/api/v1/products", "q", "%"))).isEmpty();

        // By id: these of the firm's products, by name; another firm's id isn't found.
        assertThat(ids(read("/api/v1/products", "ids", oil + "," + atta + "," + elsewhere))).containsExactly(atta, oil);
        List<String> many = new ArrayList<>();
        for (int i = 0; i < 101; i++) many.add(String.valueOf(i + 1));
        assertStatus(call(owner, firmA, get("/api/v1/products").param("ids", String.join(",", many))), 400);
    }

}
