package com.server.multifirm;

import tools.jackson.databind.JsonNode;
import com.server.model.FirmRole;
import com.server.model.Shop;
import com.server.model.User;
import com.server.security.AccessCache;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.ClassPathResource;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.MediaType;
import org.springframework.jdbc.datasource.init.ScriptUtils;
import org.springframework.test.web.servlet.MvcResult;

import javax.sql.DataSource;
import java.sql.Connection;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

/**
 * The Viewer role is gone (owner, 31 Oct 2026: "Remove the viewer role, not needed"). On a database
 * that still has Viewers, data.sql takes their access away and never gives them a role that may do
 * more: each Viewer membership is deleted with a line in that firm's activity log; someone left with
 * no firm can't sign in; someone with another firm keeps it. Then the role rules refuse VIEWER, and
 * the app refuses it as a role to give.
 */
class ViewerRoleRemovedTest extends MultiFirmTestBase {

    @Autowired private DataSource dataSource;
    @Autowired private AccessCache accessCache;

    private void runDataSql() throws Exception {
        try (Connection c = dataSource.getConnection()) {
            ScriptUtils.executeSqlScript(c, new ClassPathResource("data.sql"));
        }
        accessCache.evictAll();
    }

    /**
     * The role rules as they were before 31 Oct 2026: both still allow VIEWER. They also keep the roles
     * added since (OWNER and CUSTOM memberships, 16 Nov 2026), so rows other tests made still fit.
     */
    private void oldRules() {
        jdbc.execute("ALTER TABLE shop_members DROP CONSTRAINT IF EXISTS shop_members_role_check");
        jdbc.execute("ALTER TABLE shop_members ADD CONSTRAINT shop_members_role_check"
                + " CHECK (role IN ('OWNER', 'MANAGER', 'CASHIER', 'INVENTORY_MANAGER', 'ACCOUNTANT', 'CUSTOM', 'VIEWER'))");
        jdbc.execute("ALTER TABLE users DROP CONSTRAINT IF EXISTS users_role_check");
        jdbc.execute("ALTER TABLE users ADD CONSTRAINT users_role_check"
                + " CHECK (role IN ('SUPER_ADMIN', 'OWNER', 'MANAGER', 'CASHIER', 'INVENTORY_MANAGER', 'ACCOUNTANT', 'CUSTOM', 'VIEWER'))");
    }

    /** A Viewer as an older build saved one: users.role VIEWER. */
    private long viewer(String name) {
        return jdbc.queryForObject("""
                INSERT INTO users (name, email, password_hash, role, owner_id, is_active, created_at, updated_at)
                VALUES (?, ?, ?, 'VIEWER', ?, true, now(), now()) RETURNING id""",
                Long.class, name + " " + run, name + "-" + run + "@test.local", passwordEncoder.encode("secret123"),
                owner.getId());
    }

    private void membership(Shop shop, long userId, String role) {
        jdbc.update("INSERT INTO shop_members (shop_id, user_id, role, created_at) VALUES (?, ?, ?, now())",
                shop.getId(), userId, role);
    }

    private List<Map<String, Object>> removals(long userId) {
        return jdbc.queryForList("""
                SELECT shop_id, user_id, actor_name, actor_role, area, details, changes FROM audit_log
                 WHERE action = 'STAFF_ACCESS_CHANGED' AND entity_type = 'USER' AND entity_id = ? ORDER BY id""", userId);
    }

    private MvcResult login(String email) throws Exception {
        return mvc.perform(post("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("email", email, "password", "secret123")))).andReturn();
    }

    @Test
    void viewersLoseThatFirm_neverGetMoreRights_andTheRulesRefuseViewerAfter() throws Exception {
        oldRules();
        long onlyViewer = viewer("only-viewer");
        membership(firmA, onlyViewer, "VIEWER");
        long alsoCashier = viewer("also-cashier");
        membership(firmA, alsoCashier, "VIEWER");
        membership(firmB, alsoCashier, "CASHIER");

        runDataSql();

        // No Viewer is left anywhere; the Cashier membership in B stays as it was.
        assertThat(jdbc.queryForObject("SELECT count(*) FROM shop_members WHERE role = 'VIEWER'", Long.class)).isZero();
        assertThat(jdbc.queryForList("SELECT shop_id || ':' || role FROM shop_members WHERE user_id IN (?, ?) ORDER BY user_id",
                String.class, onlyViewer, alsoCashier)).containsExactly(firmB.getId() + ":CASHIER");
        // users.role no longer says VIEWER: the remaining firm's role, or CASHIER (it opens nothing).
        assertThat(jdbc.queryForObject("SELECT role FROM users WHERE id = ?", String.class, alsoCashier)).isEqualTo("CASHIER");
        Map<String, Object> left = jdbc.queryForMap("SELECT role, is_active FROM users WHERE id = ?", onlyViewer);
        assertThat(left.get("role")).isEqualTo("CASHIER");
        assertThat(left.get("is_active")).isEqualTo(true);

        // One line in firm A's activity log for each, as Staff writes a removal.
        for (long id : List.of(onlyViewer, alsoCashier)) {
            List<Map<String, Object>> logged = removals(id);
            assertThat(logged).hasSize(1);
            Map<String, Object> e = logged.get(0);
            assertThat(e.get("shop_id")).isEqualTo(firmA.getId());
            assertThat(e.get("user_id")).isNull();
            assertThat(e.get("actor_name")).isEqualTo("Munim");
            assertThat(e.get("actor_role")).isNull();
            assertThat(e.get("area")).isEqualTo("STAFF");
            assertThat((String) e.get("details")).endsWith(" can no longer open this firm");
        }
        // The owner reads it on the person's Staff history: Role, Viewer → nothing.
        JsonNode history = body(call(owner, null, get("/api/v1/people/" + onlyViewer + "/history")));
        JsonNode change = null;
        for (JsonNode h : history.path("history")) {
            if ("STAFF_ACCESS_CHANGED".equals(h.path("action").asString())) change = h.path("changes").get(0);
        }
        assertThat(change).isNotNull();
        assertThat(change.path("field").asString()).isEqualTo("Role");
        assertThat(change.path("from").asString()).isEqualTo("Viewer");
        assertThat(change.path("to").isNull()).isTrue();

        // The rules no longer allow VIEWER.
        assertThatThrownBy(() -> membership(firmA, onlyViewer, "VIEWER")).isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update("UPDATE users SET role = 'VIEWER' WHERE id = ?", onlyViewer))
                .isInstanceOf(DataIntegrityViolationException.class);

        // With no firm left they can't sign in, like anyone taken off every firm.
        MvcResult refused = login("only-viewer-" + run + "@test.local");
        assertThat(refused.getResponse().getStatus()).isEqualTo(400);
        assertThat(refused.getResponse().getContentAsString()).contains("You don't have access to any firm. Ask the owner.");
        // With another firm they work there, as a Cashier, and nowhere else.
        User cashierNow = users.findById(alsoCashier).orElseThrow();
        assertThat(login(cashierNow.getEmail()).getResponse().getStatus()).isEqualTo(200);
        JsonNode me = body(call(cashierNow, null, get("/api/v1/auth/me")));
        assertThat(me.path("firms")).hasSize(1);
        assertThat(me.path("firms").get(0).path("id").asLong()).isEqualTo(firmB.getId());
        assertThat(me.path("firms").get(0).path("role").asString()).isEqualTo("CASHIER");

        // Another start changes nothing and logs nothing more.
        runDataSql();
        assertThat(removals(onlyViewer)).hasSize(1);
        assertThat(removals(alsoCashier)).hasSize(1);
    }

    @Test
    void viewerIsNoLongerARoleToGive() throws Exception {
        assertThat(FirmRole.parse("VIEWER")).isNull();
        MvcResult added = call(owner, null, post("/api/v1/people"), Map.of("name", "New Person",
                "email", "new-" + run + "@test.local", "password", "Kirana-" + run + "-77",
                "firms", List.of(Map.of("shopId", firmA.getId(), "role", "VIEWER"))));
        assertThat(added.getResponse().getStatus()).isEqualTo(400);
        assertThat(body(added).path("error").asString()).isEqualTo("Invalid role: VIEWER");
        assertThat(users.findByEmail("new-" + run + "@test.local")).isEmpty();

        MvcResult changed = call(owner, null, put("/api/v1/people/" + cashier.getId() + "/firms"),
                Map.of("firms", List.of(Map.of("shopId", firmA.getId(), "role", "VIEWER"))));
        assertThat(changed.getResponse().getStatus()).isEqualTo(400);
        assertThat(body(changed).path("error").asString()).isEqualTo("Invalid role: VIEWER");
        assertThat(jdbc.queryForObject("SELECT role FROM shop_members WHERE shop_id = ? AND user_id = ?", String.class,
                firmA.getId(), cashier.getId())).isEqualTo("CASHIER");
    }
}
