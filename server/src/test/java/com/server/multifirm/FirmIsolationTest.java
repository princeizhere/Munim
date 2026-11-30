package com.server.multifirm;

import tools.jackson.databind.JsonNode;
import com.server.security.RouteClass;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpMethod;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.servlet.mvc.method.RequestMappingInfo;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

/** A person can never see or touch a firm they weren't given. */
class FirmIsolationTest extends MultiFirmTestBase {

    @Autowired private RequestMappingHandlerMapping handlerMapping;
    @Autowired private DataSource dataSource;
    @Autowired private com.server.security.AccessCache accessCache;

    /** Every firm route in the app, read from Spring's own request mappings. */
    private List<String[]> firmRoutes() {
        List<String[]> out = new ArrayList<>();
        for (Map.Entry<RequestMappingInfo, ?> e : handlerMapping.getHandlerMethods().entrySet()) {
            RequestMappingInfo info = e.getKey();
            Set<String> patterns = info.getPatternValues();
            Set<RequestMethod> methods = info.getMethodsCondition().getMethods();
            for (String pattern : patterns) {
                String path = pattern.replaceAll("\\{[^}]+}", "1");
                for (RequestMethod m : methods.isEmpty() ? Set.of(RequestMethod.GET) : methods) {
                    if (RouteClass.of(m.name(), path) == RouteClass.FIRM) out.add(new String[]{m.name(), path});
                }
            }
        }
        return out;
    }

    @Test
    void sweep_everyFirmRouteRefusesAFirmThePersonWasNotGiven() throws Exception {
        List<String[]> routes = firmRoutes();
        System.out.println("[sweep] firm routes checked: " + routes.size());
        assertThat(routes).hasSizeGreaterThan(60);
        for (String[] r : routes) {
            var req = MockMvcRequestBuilders.request(HttpMethod.valueOf(r[0]), r[1]);
            // Cashier of A, sending B's id.
            MvcResult res = call(cashier, firmB, req);
            assertThat(res.getResponse().getStatus()).as(r[0] + " " + r[1] + " as A's cashier with B").isEqualTo(403);
            assertThat(body(res).path("code").asString()).isEqualTo("FIRM_ACCESS");
            // Owner of A and B, sending another owner's firm.
            res = call(owner, firmC, MockMvcRequestBuilders.request(HttpMethod.valueOf(r[0]), r[1]));
            assertThat(res.getResponse().getStatus()).as(r[0] + " " + r[1] + " as owner with C").isEqualTo(403);
            // Owner of two open firms with no firm chosen: never guess.
            res = call(owner, null, MockMvcRequestBuilders.request(HttpMethod.valueOf(r[0]), r[1]));
            assertThat(res.getResponse().getStatus()).as(r[0] + " " + r[1] + " owner without header").isEqualTo(409);
            // Own firms that can't be opened: pending and suspended.
            res = call(owner, firmD, MockMvcRequestBuilders.request(HttpMethod.valueOf(r[0]), r[1]));
            assertThat(res.getResponse().getStatus()).as(r[0] + " " + r[1] + " pending firm").isEqualTo(403);
            res = call(pausedOwner, firmE, MockMvcRequestBuilders.request(HttpMethod.valueOf(r[0]), r[1]));
            assertThat(res.getResponse().getStatus()).as(r[0] + " " + r[1] + " suspended firm").isEqualTo(403);
        }
    }

    @Test
    void foreignIdsInsideYourOwnFirmAreNotFound() throws Exception {
        assertThat(call(cashier, firmA, get("/api/v1/customers/" + customerA.getId())).getResponse().getStatus()).isEqualTo(200);
        assertThat(call(cashier, firmA, get("/api/v1/customers/" + customerB.getId())).getResponse().getStatus()).isEqualTo(404);
        assertThat(call(mixed, firmA, get("/api/v1/customers/" + customerB.getId() + "/bills")).getResponse().getStatus()).isEqualTo(404);
        assertThat(call(owner, firmA, put("/api/v1/customers/" + customerB.getId()),
                Map.of("name", "Hacked")).getResponse().getStatus()).isEqualTo(404);
        assertThat(customers.findById(customerB.getId()).orElseThrow().getName()).startsWith("Cust B");
    }

    @Test
    void singleFirmPersonWorksWithoutHeader_andServerSaysWhichFirmItUsed() throws Exception {
        MvcResult res = call(cashier, null, get("/api/v1/customers"));
        assertThat(res.getResponse().getStatus()).isEqualTo(200);
        assertThat(res.getResponse().getHeader("X-Shop-Id-Used")).isEqualTo(String.valueOf(firmA.getId()));
        res = call(owner, firmB, get("/api/v1/customers"));
        assertThat(res.getResponse().getHeader("X-Shop-Id-Used")).isEqualTo(String.valueOf(firmB.getId()));
        res = call(owner, firmB, get("/api/v1/people"));
        assertThat(res.getResponse().getHeader("X-Shop-Id-Used")).isEqualTo("none");
    }

    @Test
    void roleIsPerFirm() throws Exception {
        // Cashier in A: no suppliers. Manager in B: suppliers yes, settings no (an empty change: the
        // owner gets past the permission check and is refused only for what's missing).
        assertThat(call(mixed, firmA, get("/api/v1/suppliers")).getResponse().getStatus()).isEqualTo(403);
        assertThat(call(mixed, firmB, get("/api/v1/suppliers")).getResponse().getStatus()).isEqualTo(200);
        assertThat(call(mixed, firmB, put("/api/v1/shop"), Map.of()).getResponse().getStatus()).isEqualTo(403);
        assertThat(call(owner, firmB, put("/api/v1/shop"), Map.of()).getResponse().getStatus()).isNotEqualTo(403);
    }

    @Test
    void accountRoutesIgnoreABadHeader_butFirmDetailsNeverGoToAnotherFirm() throws Exception {
        var bad = shops.findById(firmC.getId()).orElseThrow();
        assertThat(call(owner, bad, get("/api/v1/people")).getResponse().getStatus()).isEqualTo(200);

        JsonNode me = body(call(owner, bad, get("/api/v1/auth/me")));
        assertThat(me.path("selectionRejected").asBoolean()).isTrue();
        assertThat(me.path("selectedFirm").path("id").asLong()).isEqualTo(firmA.getId());

        // Saving firm details with someone else's firm selected is refused, not redirected.
        MvcResult res = call(owner, firmC, put("/api/v1/shop"), Map.of("name", "Hijacked"));
        assertThat(res.getResponse().getStatus()).isEqualTo(403);
        assertThat(shops.findById(firmA.getId()).orElseThrow().getName()).startsWith("Firm A");
        assertThat(shops.findById(firmC.getId()).orElseThrow().getName()).startsWith("Firm C");

        res = call(owner, firmB, put("/api/v1/shop"), Map.of("name", "Firm B renamed " + run));
        assertThat(res.getResponse().getStatus()).isEqualTo(200);
        assertThat(shops.findById(firmB.getId()).orElseThrow().getName()).isEqualTo("Firm B renamed " + run);
        assertThat(shops.findById(firmA.getId()).orElseThrow().getName()).startsWith("Firm A");
        // A cashier can't change firm details at all.
        assertThat(call(cashier, firmA, put("/api/v1/shop"), Map.of("name", "X")).getResponse().getStatus()).isEqualTo(403);
    }

    @Test
    void meListsOnlyYourFirms_withPermissionsPerFirm() throws Exception {
        JsonNode me = body(call(mixed, firmB, get("/api/v1/auth/me")));
        assertThat(me.path("isOwner").asBoolean()).isFalse();
        assertThat(me.path("firms")).hasSize(2);
        assertThat(me.path("selectedFirm").path("id").asLong()).isEqualTo(firmB.getId());
        assertThat(me.path("selectedFirm").path("role").asString()).isEqualTo("MANAGER");
        // A Manager manages B's staff (27 Oct 2026); My firms stays the owner's.
        assertThat(me.path("accountPermissions").toString()).isEqualTo("[\"STAFF_MANAGE\"]");
        assertThat(body(call(cashier, firmA, get("/api/v1/auth/me"))).path("accountPermissions")).isEmpty();

        JsonNode ownerMe = body(call(owner, null, get("/api/v1/auth/me")));
        assertThat(ownerMe.path("isOwner").asBoolean()).isTrue();
        assertThat(ownerMe.path("accountPermissions").toString()).contains("STAFF_MANAGE");
        // A, B and D (pending); C and E (suspended, its owner on hold) belong to someone else.
        assertThat(ownerMe.path("firms")).hasSize(3);
        assertThat(ownerMe.path("firms").toString()).doesNotContain("Firm C");
        // Firm permissions never include account-level ones.
        assertThat(ownerMe.path("selectedFirm").path("permissions").toString())
                .doesNotContain("STAFF_MANAGE").doesNotContain("FIRM_MEMBER")
                .doesNotContain("PLATFORM_ADMIN");
    }

    @Test
    void removingAccessWorksOnTheVeryNextRequest() throws Exception {
        assertThat(call(mixed, firmB, get("/api/v1/customers")).getResponse().getStatus()).isEqualTo(200);
        MvcResult res = call(owner, null, put("/api/v1/people/" + mixed.getId() + "/firms"),
                Map.of("firms", List.of(Map.of("shopId", firmA.getId(), "role", "CASHIER"))));
        assertThat(res.getResponse().getStatus()).isEqualTo(200);
        assertThat(call(mixed, firmB, get("/api/v1/customers")).getResponse().getStatus()).isEqualTo(403);
        assertThat(call(mixed, firmA, get("/api/v1/customers")).getResponse().getStatus()).isEqualTo(200);

        // Switched off for every firm.
        res = call(owner, null, patch("/api/v1/people/" + mixed.getId() + "/status"), Map.of("active", false));
        assertThat(res.getResponse().getStatus()).isEqualTo(200);
        assertThat(call(mixed, firmA, get("/api/v1/customers")).getResponse().getStatus()).isNotEqualTo(200);
    }

    /**
     * A change made by another server reaches this one through Postgres NOTIFY.
     * First proves the cache really is in use: a change made with no announcement
     * is not seen (the stale answer is still served).
     */
    @Test
    void changeFromAnotherServerIsSeenThroughNotify() throws Exception {
        for (int i = 0; i < 100 && !accessCache.isCaching(); i++) Thread.sleep(50);
        assertThat(accessCache.isCaching()).as("access listener connected").isTrue();

        assertThat(call(cashier, firmA, get("/api/v1/customers")).getResponse().getStatus()).isEqualTo(200);
        jdbc.update("DELETE FROM shop_members WHERE user_id = ?", cashier.getId());
        // No announcement: the cached access is still used.
        assertThat(call(cashier, firmA, get("/api/v1/customers")).getResponse().getStatus()).isEqualTo(200);

        try (Connection c = dataSource.getConnection()) {
            c.setAutoCommit(false);
            try (PreparedStatement notify = c.prepareStatement("SELECT pg_notify('munim_access', ?)")) {
                notify.setString(1, "u:" + cashier.getId());
                notify.execute();
            }
            c.commit();
        }
        int status = 200;
        for (int i = 0; i < 40 && status == 200; i++) {
            Thread.sleep(50);
            status = call(cashier, firmA, get("/api/v1/customers")).getResponse().getStatus();
        }
        assertThat(status).isEqualTo(403);
    }

    @Test
    void peopleAndFirmsOfAnotherOwnerAreNotFound() throws Exception {
        // P can't touch O's staff, or give access to O's firms.
        assertThat(call(otherOwner, null, put("/api/v1/people/" + cashier.getId() + "/firms"),
                Map.of("firms", List.of())).getResponse().getStatus()).isEqualTo(404);
        assertThat(call(otherOwner, null, patch("/api/v1/people/" + cashier.getId() + "/password"),
                Map.of("password", "taken-over")).getResponse().getStatus()).isEqualTo(404);
        var p = body(call(otherOwner, null, post("/api/v1/people"), Map.of(
                "name", "Spy", "email", "spy-" + run + "@test.local", "password", "secret123",
                "firms", List.of(Map.of("shopId", firmA.getId(), "role", "MANAGER")))));
        assertThat(p.path("status").asInt()).isEqualTo(404);
        // A firm's own owner may make a co-owner since 16 Nov 2026 (FirmRole.OWNER); another owner
        // can't make anyone an owner of it.
        MvcResult res = call(otherOwner, null, put("/api/v1/people/" + cashier.getId() + "/firms"),
                Map.of("firms", List.of(Map.of("shopId", firmA.getId(), "role", "OWNER"))));
        assertThat(res.getResponse().getStatus()).isEqualTo(404);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM shop_members WHERE user_id = ? AND role = 'OWNER'",
                Long.class, cashier.getId())).isZero();
    }

    @Test
    void memberWithNoOpenFirmCannotSignIn_ownerCan() throws Exception {
        jdbc.update("DELETE FROM shop_members WHERE user_id = ?", cashier.getId());
        jdbc.queryForList("SELECT pg_notify('munim_access', ?)", "u:" + cashier.getId());
        MvcResult res = mvc.perform(post("/api/v1/auth/login").contentType("application/json")
                .content(json.writeValueAsString(Map.of("email", cashier.getEmail(), "password", "secret123")))).andReturn();
        assertThat(res.getResponse().getStatus()).isEqualTo(400);
        res = mvc.perform(post("/api/v1/auth/login").contentType("application/json")
                .content(json.writeValueAsString(Map.of("email", owner.getEmail(), "password", "secret123")))).andReturn();
        assertThat(res.getResponse().getStatus()).isEqualTo(200);
    }

    // ───────────────────────────── Deleted products and categories leave nothing behind ──

    @Test
    void aDeletedProductsStock_isntCountedInItsWarehouse() throws Exception {
        long second = body(call(owner, firmA, post("/api/v1/warehouses"), Map.of("name", "Second " + run))).path("id").asLong();
        long product = body(call(owner, firmA, post("/api/v1/products"),
                Map.of("name", "Gone " + run, "sellingPrice", 10, "stockQuantity", 0))).path("id").asLong();
        assertThat(call(owner, firmA, post("/api/v1/inventory/adjust"),
                Map.of("productId", product, "quantityChange", 5, "warehouseId", second)).getResponse().getStatus()).isEqualTo(200);
        assertThat(call(owner, firmA, delete("/api/v1/products/" + product)).getResponse().getStatus()).isIn(200, 204);

        JsonNode listed = null;
        for (JsonNode w : body(call(owner, firmA, get("/api/v1/warehouses?withTotals=true")))) {
            if (w.path("id").asLong() == second) listed = w;
        }
        assertThat(listed).isNotNull();
        assertThat(listed.path("productCount").asLong()).isZero();
        // So it can be switched off; the stock row and its history stay as they were.
        assertThat(call(owner, firmA, patch("/api/v1/warehouses/" + second + "/active"), Map.of("active", false))
                .getResponse().getStatus()).isEqualTo(200);
        assertThat(jdbc.queryForObject("SELECT quantity FROM warehouse_stock WHERE warehouse_id = ? AND product_id = ?",
                Integer.class, second, product)).isEqualTo(5);
    }

    @Test
    void deletingACategoryInUse_leavesItsProductsUncategorised() throws Exception {
        long category = body(call(owner, firmA, post("/api/v1/categories"), Map.of("name", "Cat " + run))).path("id").asLong();
        long product = body(call(owner, firmA, post("/api/v1/products"),
                Map.of("name", "Filed " + run, "sellingPrice", 10, "categoryId", category))).path("id").asLong();
        long deleted = body(call(owner, firmA, post("/api/v1/products"),
                Map.of("name", "Filed gone " + run, "sellingPrice", 10, "categoryId", category))).path("id").asLong();
        call(owner, firmA, delete("/api/v1/products/" + deleted));

        assertThat(call(owner, firmA, delete("/api/v1/categories/" + category)).getResponse().getStatus()).isEqualTo(204);
        JsonNode p = body(call(owner, firmA, get("/api/v1/products/" + product)));
        assertThat(p.path("name").asString()).isEqualTo("Filed " + run);
        assertThat(p.path("categoryId").isNull()).isTrue();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM products WHERE category_id = ?", Long.class, category)).isZero();
    }
}
