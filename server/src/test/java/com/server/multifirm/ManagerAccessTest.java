package com.server.multifirm;

import tools.jackson.databind.JsonNode;
import com.server.model.FirmRole;
import com.server.model.User;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MvcResult;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.*;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

/**
 * The Manager has the Owner's permissions in a firm (decided 27 Oct 2026), with these left to the
 * Owner alone: settings. So a Manager edits products,
 * categories and suppliers, and manages the staff of the firms where they're Manager, and only
 * there: never the Owner's account, never the Owner role, never themselves, and never anyone's
 * access to another firm. Every other role is as it was.
 * <p>
 * Firm A (owner O): Manager N, cashier S, and T, a Cashier in A and in B. Firm B: M (a Cashier in
 * A and the Manager in B) and U, a Cashier in B only.
 */
class ManagerAccessTest extends VerifyFixtures {

    private User manager, twoFirms, bOnly;

    @BeforeEach
    void people() {
        manager = staff("manager", FirmRole.MANAGER);
        twoFirms = staff("two-firms", FirmRole.CASHIER);
        member(firmB, twoFirms, FirmRole.CASHIER);
        bOnly = user("b-only", User.Role.CASHIER, owner);
        member(firmB, bOnly, FirmRole.CASHIER);
    }

    // ───────────────────────────────────────────────────────────── helpers ──

    /** A member of firm A with {@code role}, working for owner O. */
    private User staff(String name, FirmRole role) {
        User u = user(name, role.toRole(), owner);
        member(firmA, u, role);
        return u;
    }

    private static int status(MvcResult r) {
        return r.getResponse().getStatus();
    }

    private MvcResult asManager(org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder req, Object body)
            throws Exception {
        return body == null ? call(manager, null, req) : call(manager, null, req, body);
    }

    private static Map<String, Object> firms(Object... shopAndRole) {
        List<Map<String, Object>> list = new ArrayList<>();
        for (int i = 0; i < shopAndRole.length; i += 2) list.add(Map.of("shopId", shopAndRole[i], "role", shopAndRole[i + 1]));
        return Map.of("firms", list);
    }

    /** "firm id:role" for each firm the person works in, sorted. */
    private List<String> memberships(User u) {
        return jdbc.queryForList("SELECT shop_id || ':' || role FROM shop_members WHERE user_id = ? ORDER BY shop_id",
                String.class, u.getId());
    }

    private Map<String, Object> account(User u) {
        return jdbc.queryForMap("SELECT email, is_active, password_hash, owner_id FROM users WHERE id = ?", u.getId());
    }

    /** The people the caller's Staff page lists, by id. */
    private Map<Long, JsonNode> listed(User who) throws Exception {
        MvcResult r = call(who, null, GET("/api/v1/people"));
        assertStatus(r, 200);
        Map<Long, JsonNode> out = new LinkedHashMap<>();
        for (JsonNode p : body(r)) out.put(p.path("id").asLong(), p);
        return out;
    }

    private static List<Long> firmIds(JsonNode person) {
        List<Long> ids = new ArrayList<>();
        for (JsonNode f : person.path("firms")) ids.add(f.path("shopId").asLong());
        return ids;
    }

    // ──────────────────────────────────────────── catalogue and suppliers ──

    @Test
    void aManager_editsProductsCategoriesAndSuppliers() throws Exception {
        MvcResult cat = call(manager, firmA, post("/api/v1/categories"), Map.of("name", "Oils " + run));
        assertStatus(cat, 201);
        MvcResult made = call(manager, firmA, post("/api/v1/products"),
                Map.of("name", "Oil " + run, "sellingPrice", 150, "categoryId", body(cat).path("id").asLong()));
        assertStatus(made, 201);
        long oil = body(made).path("id").asLong();
        assertStatus(call(manager, firmA, put("/api/v1/products/" + oil), Map.of("name", "Oil 1L " + run, "sellingPrice", 155)), 200);
        assertThat(jdbc.queryForObject("SELECT name FROM products WHERE id = ?", String.class, oil)).isEqualTo("Oil 1L " + run);
        MockMultipartFile csv = new MockMultipartFile("file", "products.csv", "text/csv",
                ("name,price,mrp\nDal " + run + ",80,90\n").getBytes(StandardCharsets.UTF_8));
        assertThat(status(listImport(manager, firmA, "products", csv.getOriginalFilename(), "text/csv", csv.getBytes(), null))).isEqualTo(201);
        assertThat(status(call(manager, firmA, delete("/api/v1/products/" + oil)))).isEqualTo(204);

        MvcResult sup = call(manager, firmA, post("/api/v1/suppliers"), Map.of("name", "Oil Co " + run));
        assertThat(status(sup)).as(sup.getResponse().getContentAsString()).isIn(200, 201);
        long supplier = body(sup).path("id").asLong();
        assertStatus(call(manager, firmA, put("/api/v1/suppliers/" + supplier), Map.of("name", "Oil Co " + run, "company", "Tata")), 200);
        duePurchase(firmA, supplier, product(firmA, "Ghee", 500, 1, null), 2, 400);
        MvcResult paid = call(manager, firmA, post("/api/v1/suppliers/" + supplier + "/payments"),
                Map.of("amount", 300, "paymentMode", "CASH"));
        assertThat(status(paid)).as(paid.getResponse().getContentAsString()).isIn(200, 201);
        assertThat(supplierDue(supplier)).isEqualByComparingTo("500");
        // Logged as the Manager's.
        assertThat(jdbc.queryForObject("SELECT actor_role FROM audit_log WHERE shop_id = ? AND action = 'SUPPLIER_EDITED'"
                + " AND entity_id = ?", String.class, firmA.getId(), supplier)).isEqualTo("MANAGER");

        // Everyone else is as before: no catalogue or supplier edits.
        for (User u : List.of(cashier, staff("accountant", FirmRole.ACCOUNTANT), staff("inventory", FirmRole.INVENTORY_MANAGER))) {
            assertThat(status(call(u, firmA, post("/api/v1/categories"), Map.of("name", "X " + run)))).as(u.getName()).isEqualTo(403);
            assertThat(status(call(u, firmA, post("/api/v1/suppliers"), Map.of("name", "X " + run)))).as(u.getName()).isEqualTo(403);
            assertThat(status(call(u, firmA, put("/api/v1/suppliers/" + supplier), Map.of("name", "X " + run)))).as(u.getName()).isEqualTo(403);
            assertThat(status(call(u, firmA, post("/api/v1/suppliers/" + supplier + "/payments"),
                    Map.of("amount", 1, "paymentMode", "CASH")))).as(u.getName()).isEqualTo(403);
        }
        assertThat(supplierDue(supplier)).isEqualByComparingTo("500");
    }

    // ─────────────────────────────────────────────── still the Owner's own ──

    @Test
    void settings_stayTheOwners() throws Exception {
        assertThat(status(call(manager, firmA, put("/api/v1/shop"), Map.of("name", "Renamed " + run)))).isEqualTo(403);
        assertThat(shops.findById(firmA.getId()).orElseThrow().getName()).isEqualTo(firmA.getName());

        // Staff, for the Manager and the owner alike.
        JsonNode me = body(call(manager, firmA, GET("/api/v1/auth/me")));
        assertThat(me.path("accountPermissions").toString()).isEqualTo("[\"STAFF_MANAGE\"]");
        assertThat(me.path("selectedFirm").path("permissions").toString())
                .contains("PRODUCTS_MANAGE", "SUPPLIERS_MANAGE", "BILLING_PRICE_CHANGE")
                .doesNotContain("SETTINGS_MANAGE", "STAFF_MANAGE");
        assertThat(body(call(owner, null, GET("/api/v1/auth/me"))).path("accountPermissions").toString())
                .isEqualTo("[\"STAFF_MANAGE\"]");
        // Nobody else gets Staff.
        for (User u : List.of(cashier, staff("accountant", FirmRole.ACCOUNTANT), staff("inventory", FirmRole.INVENTORY_MANAGER))) {
            assertThat(body(call(u, firmA, GET("/api/v1/auth/me"))).path("accountPermissions")).as(u.getName()).isEmpty();
            assertThat(status(call(u, null, GET("/api/v1/people")))).as(u.getName()).isEqualTo(403);
            assertThat(status(call(u, null, post("/api/v1/people"), Map.of("name", "X", "email", "x-" + run + "@test.local",
                    "password", "secret123", "firms", List.of(Map.of("shopId", firmA.getId(), "role", "CASHIER"))))))
                    .as(u.getName()).isEqualTo(403);
        }
    }

    // ──────────────────────────────────────────────────────────────── staff ──

    @Test
    void aManagersStaffPage_listsTheirFirmsPeople_inTheirFirmsOnly() throws Exception {
        Map<Long, JsonNode> seen = listed(manager);
        assertThat(seen.keySet()).contains(manager.getId(), cashier.getId(), mixed.getId(), twoFirms.getId())
                .doesNotContain(owner.getId(), bOnly.getId());
        for (JsonNode p : seen.values()) assertThat(firmIds(p)).as(p.path("name").asString()).containsExactly(firmA.getId());
        assertThat(seen.get(twoFirms.getId()).path("worksElsewhere").asBoolean()).isTrue();
        assertThat(seen.get(cashier.getId()).path("worksElsewhere").asBoolean()).isFalse();

        // M manages B: B's people, B only.
        Map<Long, JsonNode> inB = listed(mixed);
        assertThat(inB.keySet()).contains(mixed.getId(), twoFirms.getId(), bOnly.getId()).doesNotContain(cashier.getId(), manager.getId());
        for (JsonNode p : inB.values()) assertThat(firmIds(p)).containsExactly(firmB.getId());

        // The owner still sees everyone, in every firm.
        Map<Long, JsonNode> all = listed(owner);
        assertThat(firmIds(all.get(twoFirms.getId()))).containsExactly(firmA.getId(), firmB.getId());
        assertThat(all.get(twoFirms.getId()).path("worksElsewhere").asBoolean()).isFalse();
    }

    @Test
    void aManager_addsPeopleAndChangesRoles_inTheirFirmOnly() throws Exception {
        String email = "new-" + run + "@test.local";
        Map<String, Object> person = new HashMap<>(Map.of("name", "New " + run, "email", email, "password", "secret123"));
        person.putAll(firms(firmA.getId(), "CASHIER"));
        MvcResult added = asManager(post("/api/v1/people"), person);
        assertStatus(added, 201);
        long id = body(added).path("id").asLong();
        assertThat(account(users.findById(id).orElseThrow()).get("owner_id")).isEqualTo(owner.getId());
        Map<String, Object> entry = jdbc.queryForMap("SELECT actor_name, actor_role FROM audit_log WHERE shop_id = ?"
                + " AND action = 'STAFF_ADDED' AND entity_id = ?", firmA.getId(), id);
        assertThat(entry.get("actor_name")).isEqualTo(manager.getName());
        assertThat(entry.get("actor_role")).isEqualTo("MANAGER");

        // Not into another firm, and never as Owner.
        Map<String, Object> intoB = new HashMap<>(Map.of("name", "B " + run, "email", "b-" + email, "password", "secret123"));
        intoB.putAll(firms(firmB.getId(), "CASHIER"));
        assertThat(status(asManager(post("/api/v1/people"), intoB))).isEqualTo(404);
        intoB.putAll(firms(firmA.getId(), "CASHIER", firmB.getId(), "CASHIER"));
        assertThat(status(asManager(post("/api/v1/people"), intoB))).isEqualTo(404);
        // Owner is a real membership since 16 Nov 2026, but only an owner may give it: a Manager is refused.
        intoB.putAll(firms(firmA.getId(), "OWNER"));
        assertThat(status(asManager(post("/api/v1/people"), intoB))).isEqualTo(403);
        assertThat(users.findByEmail("b-" + email)).isEmpty();

        // T works in A and B: the Manager of A changes A, and B stays as it was.
        MvcResult changed = asManager(put("/api/v1/people/" + twoFirms.getId() + "/firms"), firms(firmA.getId(), "INVENTORY_MANAGER"));
        assertStatus(changed, 200);
        assertThat(firmIds(body(changed))).containsExactly(firmA.getId());
        assertThat(memberships(twoFirms)).containsExactly(firmA.getId() + ":INVENTORY_MANAGER", firmB.getId() + ":CASHIER");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_log WHERE shop_id = ? AND action = 'STAFF_ACCESS_CHANGED'"
                + " AND entity_id = ?", Long.class, firmB.getId(), twoFirms.getId())).isZero();
        // Naming B, or making them Owner (only an owner may, since 16 Nov 2026), is refused and changes nothing.
        assertThat(status(asManager(put("/api/v1/people/" + twoFirms.getId() + "/firms"),
                firms(firmA.getId(), "CASHIER", firmB.getId(), "MANAGER")))).isEqualTo(404);
        assertThat(status(asManager(put("/api/v1/people/" + twoFirms.getId() + "/firms"), firms(firmA.getId(), "OWNER")))).isEqualTo(403);
        assertThat(memberships(twoFirms)).containsExactly(firmA.getId() + ":INVENTORY_MANAGER", firmB.getId() + ":CASHIER");
        // Another Manager of A may be changed too: the same rights.
        User second = staff("second", FirmRole.MANAGER);
        assertStatus(asManager(put("/api/v1/people/" + second.getId() + "/firms"), firms(firmA.getId(), "CASHIER")), 200);
    }

    @Test
    void aManager_neverReachesTheOwner_themselves_orAnotherFirmsPeople() throws Exception {
        for (User target : List.of(owner, bOnly)) {
            String p = "/api/v1/people/" + target.getId();
            assertThat(status(asManager(put(p + "/firms"), firms(firmA.getId(), "CASHIER")))).isEqualTo(404);
            assertThat(status(asManager(patch(p + "/status"), Map.of("active", false)))).isEqualTo(404);
            assertThat(status(asManager(patch(p + "/password"), Map.of("password", "secret999")))).isEqualTo(404);
            assertThat(status(asManager(delete(p + "/avatar"), null))).isEqualTo(404);
            assertThat(status(asManager(delete(p), null))).isEqualTo(404);
            assertThat(status(asManager(GET(p + "/history"), null))).isEqualTo(404);
        }
        Map<String, Object> ownerBefore = account(owner);

        // Themselves: no new role, no switching off, no new password, no deleting.
        String self = "/api/v1/people/" + manager.getId();
        Map<String, Object> selfBefore = account(manager);
        for (MvcResult r : List.of(
                asManager(put(self + "/firms"), firms(firmA.getId(), "CASHIER")),
                asManager(patch(self + "/status"), Map.of("active", false)),
                asManager(patch(self + "/password"), Map.of("password", "secret999")),
                asManager(delete(self + "/avatar"), null),
                asManager(delete(self), null))) {
            assertThat(status(r)).as(r.getRequest().getMethod() + " " + r.getRequest().getRequestURI()).isEqualTo(403);
            assertThat(body(r).path("error").asString()).isEqualTo("You can't change your own access. Ask the Owner.");
        }
        assertThat(account(manager)).isEqualTo(selfBefore);
        assertThat(memberships(manager)).containsExactly(firmA.getId() + ":MANAGER");
        assertThat(account(owner)).isEqualTo(ownerBefore);
        assertThat(account(bOnly).get("is_active")).isEqualTo(true);
    }

    @Test
    void aManager_changesSomeonesAccount_onlyWhenTheyWorkInNoOtherFirm() throws Exception {
        // T also works in B: switching off, a new password or removing the photo would reach B too.
        Map<String, Object> before = account(twoFirms);
        String t = "/api/v1/people/" + twoFirms.getId();
        for (MvcResult r : List.of(
                asManager(patch(t + "/status"), Map.of("active", false)),
                asManager(patch(t + "/password"), Map.of("password", "secret999")),
                asManager(delete(t + "/avatar"), null))) {
            assertThat(status(r)).isEqualTo(403);
            assertThat(body(r).path("error").asString()).isEqualTo(twoFirms.getName() + " also works in a firm you don't manage. Ask the Owner.");
        }
        assertThat(account(twoFirms)).isEqualTo(before);

        // S works only in A: the Manager may.
        String s = "/api/v1/people/" + cashier.getId();
        assertStatus(asManager(patch(s + "/password"), Map.of("password", "secret999")), 204);
        assertStatus(asManager(patch(s + "/status"), Map.of("active", false)), 200);
        assertThat(account(cashier).get("is_active")).isEqualTo(false);
        assertThat(jdbc.queryForObject("SELECT actor_role FROM audit_log WHERE shop_id = ? AND action = 'STAFF_DISABLED'"
                + " AND entity_id = ?", String.class, firmA.getId(), cashier.getId())).isEqualTo("MANAGER");
    }

    @Test
    void aManagerRemovingSomeone_takesThemOutOfTheirFirmOnly() throws Exception {
        Map<String, Object> before = account(twoFirms);
        assertStatus(asManager(delete("/api/v1/people/" + twoFirms.getId()), null), 204);
        // Out of A; still in B, with the same account.
        assertThat(memberships(twoFirms)).containsExactly(firmB.getId() + ":CASHIER");
        assertThat(account(twoFirms)).isEqualTo(before);
        assertThat(status(call(twoFirms, firmB, GET("/api/v1/customers")))).isEqualTo(200);
        assertThat(status(call(twoFirms, firmA, GET("/api/v1/customers")))).isEqualTo(403);
        assertThat(jdbc.queryForObject("SELECT actor_role FROM audit_log WHERE shop_id = ? AND action = 'STAFF_REMOVED'"
                + " AND entity_id = ?", String.class, firmA.getId(), twoFirms.getId())).isEqualTo("MANAGER");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_log WHERE shop_id = ? AND action = 'STAFF_REMOVED'"
                + " AND entity_id = ?", Long.class, firmB.getId(), twoFirms.getId())).isZero();

        // Someone who worked only in A: out of A, but deleting the account is the owner's.
        Map<String, Object> sBefore = account(cashier);
        assertStatus(asManager(delete("/api/v1/people/" + cashier.getId()), null), 204);
        assertThat(memberships(cashier)).isEmpty();
        assertThat(account(cashier)).isEqualTo(sBefore);
        assertThat(listed(owner).get(cashier.getId()).path("firms")).isEmpty();
        assertThat(listed(manager)).doesNotContainKey(cashier.getId());
    }

    @Test
    void aManager_readsStaffHistory_ofTheirFirmOnly() throws Exception {
        // The owner changes T's role in B; the Manager of A changes it in A.
        assertStatus(call(owner, null, put("/api/v1/people/" + twoFirms.getId() + "/firms"),
                firms(firmA.getId(), "CASHIER", firmB.getId(), "INVENTORY_MANAGER")), 200);
        assertStatus(asManager(put("/api/v1/people/" + twoFirms.getId() + "/firms"), firms(firmA.getId(), "ACCOUNTANT")), 200);

        JsonNode h = body(asManager(GET("/api/v1/people/" + twoFirms.getId() + "/history"), null));
        assertThat(h.path("changedByName").asString()).isEqualTo(manager.getName());
        List<String> changes = new ArrayList<>();
        for (JsonNode e : h.path("history")) {
            if (!"STAFF_ACCESS_CHANGED".equals(e.path("action").asString())) continue;
            for (JsonNode c : e.path("changes")) changes.add(c.path("from").asString() + " → " + c.path("to").asString());
        }
        // Only A's change: B's (Cashier → Inventory manager) is never shown to A's Manager.
        assertThat(changes).containsExactly("Cashier → Accountant");

        // The owner sees both.
        JsonNode all = body(call(owner, null, GET("/api/v1/people/" + twoFirms.getId() + "/history")));
        assertThat(all.path("history").toString()).contains("Inventory manager", "Accountant");
    }
}
