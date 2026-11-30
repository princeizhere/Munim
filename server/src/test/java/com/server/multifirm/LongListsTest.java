package com.server.multifirm;

import tools.jackson.databind.JsonNode;
import com.server.model.Product;
import com.server.model.Shop;
import com.server.model.User;
import com.server.repository.ProductRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

/**
 * Lists that grow without end, a page at a time (long-term speed pass, 31 Oct 2026): one godown's
 * stock, paged and searched by the database, with its cards.
 */
class LongListsTest extends MultiFirmTestBase {

    @Autowired private ProductRepository products;

    private static void assertStatus(MvcResult r, int expected) throws Exception {
        assertThat(r.getResponse().getStatus()).as(r.getResponse().getContentAsString()).isEqualTo(expected);
    }

    private JsonNode read(User who, Shop firm, String url, String... params) throws Exception {
        MockHttpServletRequestBuilder req = get(url);
        for (int i = 0; i < params.length; i += 2) req.param(params[i], params[i + 1]);
        MvcResult r = call(who, firm, req);
        assertStatus(r, 200);
        return body(r);
    }

    private JsonNode admin(String url, String... params) throws Exception {
        return read(superAdmin, null, url, params);
    }

    private static List<Long> ids(JsonNode page, String field) {
        List<Long> out = new ArrayList<>();
        page.path("content").forEach(r -> out.add(r.path(field).asLong()));
        return out;
    }

    private Product product(Shop firm, String name, long stock) {
        return products.save(Product.builder().name(name + " " + run).shop(firm)
                .sellingPrice(BigDecimal.valueOf(50)).costPrice(BigDecimal.valueOf(40))
                .stockQuantity(BigDecimal.valueOf(stock)).lowStockThreshold(BigDecimal.valueOf(5)).unit("PC").build());
    }

    // ─────────────────────────────────────────────────────── Admin lists ──

    // ───────────────────────────────────────────────────── Firm's lists ──

    @Test
    void oneGodownsStock_isPagedAndSearched_withItsCards() throws Exception {
        Product dal = product(firmA, "Dal", 30);
        Product oil = product(firmA, "Oil", 3);
        long main = 0;
        for (JsonNode w : read(owner, firmA, "/api/v1/warehouses")) if (w.path("isDefault").asBoolean()) main = w.path("id").asLong();
        MvcResult made = call(owner, firmA, post("/api/v1/warehouses"), Map.of("name", "Back godown " + run));
        assertStatus(made, 201);
        long back = body(made).path("id").asLong();
        assertStatus(call(owner, firmA, post("/api/v1/inventory/transfer"), Map.of("fromWarehouseId", main, "toWarehouseId", back,
                "items", List.of(Map.of("productId", dal.getId(), "quantity", 10)))), 204);

        // A page's products in every godown (oil hasn't moved: all of it in the default).
        Map<String, BigDecimal> rows = new HashMap<>();
        for (JsonNode r : read(owner, firmA, "/api/v1/inventory/warehouse-stock", "productIds", dal.getId() + "," + oil.getId())) {
            rows.put(r.path("productId").asLong() + "@" + r.path("warehouseId").asLong(), r.path("quantity").decimalValue());
        }
        assertThat(rows.get(dal.getId() + "@" + main)).isEqualByComparingTo("20");
        assertThat(rows.get(dal.getId() + "@" + back)).isEqualByComparingTo("10");
        assertThat(rows.get(oil.getId() + "@" + main)).isEqualByComparingTo("3");

        // One godown's list, by name: the back godown holds dal only; the default both, found by search.
        JsonNode inBack = read(owner, firmA, "/api/v1/inventory/warehouse-stock/" + back, "inStock", "true");
        assertThat(ids(inBack, "id")).containsExactly(dal.getId());
        JsonNode found = read(owner, firmA, "/api/v1/inventory/warehouse-stock/" + main, "q", "oil " + run);
        assertThat(ids(found, "id")).containsExactly(oil.getId());
        assertThat(found.path("content").get(0).path("quantity").decimalValue()).isEqualByComparingTo("3");

        // Its cards: oil (3 ≤ 5) is low here; dal's 10 is worth 400 at cost.
        JsonNode cards = read(owner, firmA, "/api/v1/inventory/warehouse-stock/" + back + "/summary");
        assertThat(cards.path("valuation").decimalValue()).isEqualByComparingTo("400");
        assertThat(cards.path("lowStockCount").asLong()).isEqualTo(1);   // oil: none here

        // Another firm's godown isn't found; a page of more than 100 products is refused.
        assertStatus(call(owner, firmB, get("/api/v1/inventory/warehouse-stock/" + back)), 404);
        List<String> many = new ArrayList<>();
        for (int i = 0; i < 101; i++) many.add(String.valueOf(i + 1));
        assertStatus(call(owner, firmA, get("/api/v1/inventory/warehouse-stock").param("productIds", String.join(",", many))), 400);
    }

}
