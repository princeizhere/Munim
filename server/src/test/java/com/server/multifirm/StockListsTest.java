package com.server.multifirm;

import tools.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MvcResult;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

/**
 * The Inventory and Purchases pages' reads and answers (speed fixes, 30 Oct 2026): purchases a page
 * at a time, searched and filtered on the server, with their figures from GET /purchases/summary;
 * the stock list says when each product was last bought; Quick Adjust reads and answers one
 * product's stock; GET /warehouses counts products only when asked; low-stock plans in one request.
 */
class StockListsTest extends VerifyFixtures {

    private JsonNode purchases(String query) throws Exception {
        MvcResult r = call(owner, firmA, get("/api/v1/purchases" + query));
        assertStatus(r, 200);
        return body(r);
    }

    /** Purchases matching {@code q} (sent as typed). */
    private JsonNode search(String q) throws Exception {
        MvcResult r = call(owner, firmA, get("/api/v1/purchases").param("q", q));
        assertStatus(r, 200);
        return body(r);
    }

    private static List<Long> ids(JsonNode page) {
        List<Long> out = new ArrayList<>();
        page.path("content").forEach(p -> out.add(p.path("id").asLong()));
        return out;
    }

    private JsonNode purchase(long supplierId, long productId, int qty, long cost, String reference) throws Exception {
        Map<String, Object> req = new HashMap<>();
        req.put("supplierId", supplierId);
        // With an MRP: since 13 Nov 2026 a bill's products need one.
        req.put("items", List.of(Map.of("productId", productId, "quantity", qty, "costPrice", cost, "mrp", cost * 2 + 1)));
        req.put("paidAmount", 0);
        if (reference != null) req.put("supplierReference", reference);
        MvcResult r = call(owner, firmA, post("/api/v1/purchases"), req);
        assertStatus(r, 201);
        return body(r);
    }

    private JsonNode inventoryRow(long productId) throws Exception {
        MvcResult r = call(owner, firmA, get("/api/v1/inventory?page=0&size=100"));
        assertStatus(r, 200);
        for (JsonNode p : body(r).path("content")) if (p.path("id").asLong() == productId) return p;
        throw new AssertionError("product " + productId + " isn't on the stock list");
    }

    @Test
    void purchases_comeAPageAtATime_newestFirst_searchedAndFilteredOnTheServer() throws Exception {
        long salt = supplier(firmA, "Salt Co");
        long mill = supplier(firmA, "Oil Mill");
        long rock = product(firmA, "Rock Salt", 30, 0, null);
        long mustard = product(firmA, "Mustard Oil", 180, 0, null);
        long first = purchase(salt, rock, 10, 20, null).path("id").asLong();
        long second = purchase(mill, mustard, 5, 150, "INV-77").path("id").asLong();
        long third = purchase(salt, mustard, 2, 150, null).path("id").asLong();

        JsonNode page = purchases("?page=0&size=2");
        assertThat(ids(page)).containsExactly(third, second);
        assertThat(page.path("totalElements").asLong()).isEqualTo(3);
        assertThat(ids(purchases("?page=1&size=2"))).containsExactly(first);
        // Each row has its lines, so the purchase opens without another read.
        assertThat(page.path("content").get(0).path("items").get(0).path("productId").asLong()).isEqualTo(mustard);

        assertThat(ids(search("mustard"))).containsExactly(third, second);              // a line's product
        assertThat(ids(search("SALT co"))).containsExactly(third, first);               // the supplier
        assertThat(ids(search("inv-77"))).containsExactly(second);                      // the supplier's invoice
        assertThat(ids(search(page.path("content").get(1).path("purchaseNumber").asString())))
                .containsExactly(second);                                               // its number
        assertThat(ids(search("%"))).as("a typed %% is searched for as itself").isEmpty();
        assertThat(ids(search("   "))).as("blank: every purchase").containsExactly(third, second, first);
        assertThat(ids(purchases("?supplierId=" + salt))).containsExactly(third, first);
        assertThat(ids(purchases("?productId=" + rock))).containsExactly(first);
        MvcResult both = call(owner, firmA, get("/api/v1/purchases").param("supplierId", String.valueOf(salt)).param("q", "mustard"));
        assertThat(ids(body(both))).containsExactly(third);

        // Another firm's purchases never show.
        MvcResult other = call(owner, firmB, get("/api/v1/purchases"));
        assertStatus(other, 200);
        assertThat(body(other).path("content").size()).isZero();
    }

    @Test
    void summary_addsUpThisMonthAndWhatIsOwed_leavingCancelledPurchasesOut() throws Exception {
        long s = supplier(firmA, "Atta Co");
        long atta = product(firmA, "Atta", 40, 0, null);
        purchase(s, atta, 10, 30, null);                                    // Rs 300, all due
        long cancelled = purchase(s, atta, 4, 25, null).path("id").asLong(); // Rs 100
        assertStatus(call(owner, firmA, patch("/api/v1/purchases/" + cancelled + "/cancel")), 200);

        MvcResult r = call(owner, firmA, get("/api/v1/purchases/summary"));
        assertStatus(r, 200);
        assertThat(body(r).path("thisMonthSpend").decimalValue()).isEqualByComparingTo("300");
        assertThat(body(r).path("outstandingPayables").decimalValue()).isEqualByComparingTo("300");
    }

    @Test
    void stockList_saysWhenEachProductWasLastBought_cancelledPurchasesNotCounted() throws Exception {
        long s = supplier(firmA, "Dal Co");
        long dal = product(firmA, "Toor Dal", 120, 0, null);
        long never = product(firmA, "Never Bought", 10, 5, null);
        long onlyCancelled = product(firmA, "Sent Back", 10, 0, null);
        purchase(s, dal, 1, 100, null);
        JsonNode latest = purchase(s, dal, 2, 100, null);
        long back = purchase(s, onlyCancelled, 3, 5, null).path("id").asLong();
        assertStatus(call(owner, firmA, patch("/api/v1/purchases/" + back + "/cancel")), 200);

        // The latest purchase's time, as the database keeps it: Linux's clock has nanoseconds, which Postgres
        // rounds to the microsecond where Java cuts them (CI, 22 Nov 2026: …435878 vs …435879), so within 1 ms.
        assertThat(java.time.Instant.parse(inventoryRow(dal).path("lastPurchasedAt").asString()))
                .isCloseTo(java.time.Instant.parse(latest.path("purchasedAt").asString()),
                        org.assertj.core.api.Assertions.within(1, java.time.temporal.ChronoUnit.MILLIS));
        assertThat(inventoryRow(never).has("lastPurchasedAt")).isFalse();
        assertThat(inventoryRow(onlyCancelled).has("lastPurchasedAt")).isFalse();
        // Only the stock list carries it.
        MvcResult products = call(owner, firmA, get("/api/v1/products/" + dal));
        assertThat(body(products).has("lastPurchasedAt")).isFalse();
    }

    @Test
    void quickAdjust_readsOneProductsStock_andAnswersWithItAfterTheChange() throws Exception {
        long sugar = product(firmA, "Sugar", 45, 10, null);
        MvcResult listed = call(owner, firmA, get("/api/v1/warehouses"));
        long main = 0;
        for (JsonNode w : body(listed)) if (w.path("isDefault").asBoolean()) main = w.path("id").asLong();

        MvcResult before = call(owner, firmA, get("/api/v1/inventory/stock/" + sugar));
        assertStatus(before, 200);
        assertThat(body(before).path("stockQuantity").decimalValue()).isEqualByComparingTo("10");
        assertThat(quantityIn(body(before), main)).isEqualByComparingTo("10");

        MvcResult adjusted = call(owner, firmA, post("/api/v1/inventory/adjust"), Map.of(
                "productId", sugar, "quantityChange", 5, "warehouseId", main, "expectedQuantity", 10));
        assertStatus(adjusted, 200);
        assertThat(body(adjusted).path("productId").asLong()).isEqualTo(sugar);
        assertThat(body(adjusted).path("stockQuantity").decimalValue()).isEqualByComparingTo("15");
        assertThat(quantityIn(body(adjusted), main)).isEqualByComparingTo("15");
        assertThat(stock(sugar)).isEqualTo(15);

        // Another firm's product: not found, as for any other read.
        assertStatus(call(owner, firmB, get("/api/v1/inventory/stock/" + sugar)), 404);
    }

    private static BigDecimal quantityIn(JsonNode stock, long warehouseId) {
        for (JsonNode row : stock.path("warehouses")) {
            if (row.path("warehouseId").asLong() == warehouseId) return row.path("quantity").decimalValue();
        }
        return BigDecimal.ZERO;
    }

    @Test
    void warehouses_countTheirProductsOnlyWhenAsked() throws Exception {
        product(firmA, "Ghee", 500, 3, null);
        JsonNode plain = body(call(owner, firmA, get("/api/v1/warehouses")));
        // The Shop, made on first use; a new firm's default is the Shop itself (4 Nov 2026).
        assertThat(plain.size()).isGreaterThanOrEqualTo(1);
        assertThat(plain).anySatisfy(w -> assertThat(w.path("isShop").asBoolean()).isTrue());
        for (JsonNode w : plain) assertThat(w.has("productCount")).isFalse();

        JsonNode totals = body(call(owner, firmA, get("/api/v1/warehouses?withTotals=true")));
        long counted = 0;
        for (JsonNode w : totals) {
            assertThat(w.has("productCount")).isTrue();
            if (w.path("isDefault").asBoolean()) counted = w.path("productCount").asLong();
        }
        assertThat(counted).isEqualTo(1);
    }

    @Test
    void lowStockPlans_goInOneRequest_eachLogged_aDeletedProductLeftOut() throws Exception {
        long oil = product(firmA, "Oil", 150, 1, null);
        long rice = product(firmA, "Rice", 60, 0, null);
        long gone = product(firmA, "Gone", 10, 0, null);
        assertStatus(call(owner, firmA, delete("/api/v1/products/" + gone)), 204);

        MvcResult r = call(owner, firmA, post("/api/v1/purchase-plans/bulk"), Map.of("plans", List.of(
                Map.of("productId", oil, "quantity", 19),
                Map.of("productId", gone, "quantity", 20),
                Map.of("productId", rice, "quantity", 20))));
        assertStatus(r, 201);
        JsonNode made = body(r);
        assertThat(made.size()).isEqualTo(2);
        assertThat(made.get(0).path("productId").asLong()).isEqualTo(oil);
        assertThat(made.get(0).path("status").asString()).isEqualTo("PENDING");
        assertThat(made.get(1).path("productId").asLong()).isEqualTo(rice);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM audit_log WHERE shop_id = ? AND action = 'PURCHASE_PLAN_ADDED'",
                Integer.class, firmA.getId())).isEqualTo(2);

        // Another firm's product is left out the same way; another firm's supplier is refused.
        long otherFirms = product(firmB, "Theirs", 10, 0, null);
        MvcResult cross = call(owner, firmA, post("/api/v1/purchase-plans/bulk"), Map.of("plans", List.of(
                Map.of("productId", otherFirms, "quantity", 1))));
        assertStatus(cross, 201);
        assertThat(body(cross).size()).isZero();
        long theirSupplier = supplier(firmB, "Their Supplier");
        assertStatus(call(owner, firmA, post("/api/v1/purchase-plans/bulk"), Map.of("plans", List.of(
                Map.of("productId", oil, "quantity", 1, "supplierId", theirSupplier)))), 400);

        // Nothing, or more than 500 at once: refused.
        assertStatus(call(owner, firmA, post("/api/v1/purchase-plans/bulk"), Map.of("plans", List.of())), 400);
        List<Map<String, Object>> tooMany = new ArrayList<>();
        for (int i = 0; i < 501; i++) tooMany.add(Map.of("productId", oil, "quantity", 1));
        assertStatus(call(owner, firmA, post("/api/v1/purchase-plans/bulk"), Map.of("plans", tooMany)), 400);
    }
}
