package com.server.multifirm;

import com.server.model.FirmRole;
import com.server.model.Shop;
import com.server.model.User;
import com.server.security.Permission;
import com.server.security.RolePermissions;
import com.server.security.UserPrincipal;
import com.server.service.SubdomainRules;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.web.servlet.MvcResult;

import java.util.*;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

/**
 * Settings are the shop Owner's alone (decided 27 Oct 2026): the firm's details and logo, its
 * godowns, its web address and its online catalogue. Every other role in the firm (Manager,
 * Cashier, Accountant, Inventory Manager) is refused each write on the server, and
 * nothing changes; the Owner gets through every one. The routes need the OWNER role itself as
 * well as SETTINGS_MANAGE, so the permission alone, if a role were ever given it, opens nothing.
 * <p>
 * Firm A: owner O. The Owner's logo upload is left to Astra1MediaLostUpdateTest, which stubs storage:
 * here nothing may reach Supabase, and nobody else's upload gets as far as storage.
 */
class SettingsOwnerOnlyTest extends VerifyFixtures {

    /** Smallest bytes MediaService accepts as a PNG (it checks the signature only). */
    private static final byte[] PNG = {(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A, 0, 0, 0, 0};

    private long godown, spare;

    @BeforeEach
    void godowns() throws Exception {
        godown = warehouse("Godown " + run);
        spare = warehouse("Spare " + run);
    }

    // ───────────────────────────────────────────────────────────── helpers ──

    private long warehouse(String name) throws Exception {
        MvcResult r = call(owner, firmA, post("/api/v1/warehouses"), Map.of("name", name));
        assertStatus(r, 201);
        return body(r).path("id").asLong();
    }

    private static int status(MvcResult r) {
        return r.getResponse().getStatus();
    }

    private MvcResult logo(User u) throws Exception {
        return mvc.perform(multipart("/api/v1/media/shop-logo")
                .file(new MockMultipartFile("file", "logo.png", "image/png", PNG))
                .cookie(cookie(u)).header("X-Shop-Id", firmA.getId())).andReturn();
    }

    /**
     * Every settings write (and the catalogue settings read), as {@code u} in firm A: what each
     * answered. The logo upload only when {@code upload}: it must be refused before storage.
     */
    private Map<String, Integer> everySetting(User u, boolean upload) throws Exception {
        Map<String, Integer> out = new LinkedHashMap<>();
        out.put("PUT /shop", status(call(u, firmA, put("/api/v1/shop"),
                Map.of("name", "Renamed " + run, "phone", "9000000000", "address", "New road"))));
        if (upload) out.put("POST /media/shop-logo", status(logo(u)));
        out.put("DELETE /media/shop-logo", status(call(u, firmA, delete("/api/v1/media/shop-logo"))));
        out.put("POST /warehouses", status(call(u, firmA, post("/api/v1/warehouses"), Map.of("name", "Back room " + run))));
        out.put("PUT /warehouses/{id}", status(call(u, firmA, put("/api/v1/warehouses/" + godown),
                Map.of("name", "Main godown " + run))));
        out.put("PATCH /warehouses/{id}/default", status(call(u, firmA, patch("/api/v1/warehouses/" + godown + "/default"))));
        out.put("PATCH /warehouses/{id}/active", status(call(u, firmA, patch("/api/v1/warehouses/" + spare + "/active"),
                Map.of("active", false))));
        return out;
    }

    /** Firm A's settings as stored: its row, its godowns, and how many settings changes its log has. */
    private List<String> settingsOfA() {
        return List.of(
                jdbc.queryForObject("SELECT row_to_json(s)::text FROM shops s WHERE id = ?", String.class, firmA.getId()),
                String.valueOf(jdbc.queryForObject(
                        "SELECT string_agg(row_to_json(w)::text, ',' ORDER BY id) FROM warehouses w WHERE shop_id = ?",
                        String.class, firmA.getId())),
                String.valueOf(jdbc.queryForObject(
                        "SELECT COUNT(*) FROM audit_log WHERE shop_id = ? AND area = 'SETTINGS'", Long.class, firmA.getId())));
    }

    private User staff(FirmRole role) {
        User u = user("staff-" + role.name().toLowerCase(Locale.ROOT), role.toRole(), owner);
        member(firmA, u, role);
        return u;
    }

    // ─────────────────────────────────────────────────────────────── tests ──

    @Test
    void onlyTheOwnerRole_everHoldsSettingsManage() {
        assertThat(RolePermissions.forRole(User.Role.OWNER)).contains(Permission.SETTINGS_MANAGE);
        for (User.Role role : User.Role.values()) {
            if (role == User.Role.OWNER) continue;
            assertThat(RolePermissions.forRole(role)).as(role.name()).doesNotContain(Permission.SETTINGS_MANAGE);
        }
        // Since 16 Nov 2026 a firm can have more owners: an OWNER membership holds the Owner role's
        // rights, settings included (FirmRole); the firm's plan and payments stay the main owner's.
        assertThat(FirmRole.parse("OWNER")).isEqualTo(FirmRole.OWNER);
        assertThat(RolePermissions.forRole(FirmRole.OWNER.toRole())).contains(Permission.SETTINGS_MANAGE);
    }

    @Test
    void everyOtherRole_isRefusedEverySetting_andNothingChanges() throws Exception {
        List<String> before = settingsOfA();
        for (FirmRole role : FirmRole.values()) {
            // A co-owner (an OWNER membership, 16 Nov 2026) may change settings, as the owner does.
            if (role == FirmRole.OWNER) continue;
            User u = staff(role);
            assertThat(everySetting(u, true)).as(role.name()).allSatisfy((call, status) ->
                    assertThat(status).as(role + " " + call).isEqualTo(403));
            // Their own profile saves, but business fields sent with it are never theirs to change.
            assertStatus(call(u, null, put("/api/v1/auth/profile"),
                    Map.of("name", u.getName(), "email", u.getEmail(), "shopName", "Taken " + run, "shopPhone", "9111111111")), 200);
        }
        assertThat(settingsOfA()).isEqualTo(before);
        assertThat(jdbc.queryForObject("SELECT name FROM shops WHERE id = ?", String.class, firmA.getId()))
                .isEqualTo(firmA.getName());
    }

    @Test
    void theOwner_changesEverySetting() throws Exception {
        assertThat(everySetting(owner, false)).allSatisfy((call, status) ->
                assertThat(status).as("owner " + call).isIn(200, 201));
        Map<String, Object> shop = jdbc.queryForMap(
                "SELECT name, phone FROM shops WHERE id = ?", firmA.getId());
        assertThat(shop.get("name")).isEqualTo("Renamed " + run);
        // Renaming keeps the web address: it's set when the firm is created, and owners can't change
        // it (29 Oct 2026; no route changes it).
        assertThat(jdbc.queryForObject("SELECT subdomain FROM shops WHERE id = ?", String.class, firmA.getId()))
                .isEqualTo(firmA.getSubdomain());
        assertThat(jdbc.queryForObject("SELECT is_default FROM warehouses WHERE id = ?", Boolean.class, godown)).isTrue();
        assertThat(jdbc.queryForObject("SELECT active FROM warehouses WHERE id = ?", Boolean.class, spare)).isFalse();
    }

    @Test
    void aManagerWhoOwnsAnotherFirm_stillCantChangeThisOnesSettings() throws Exception {
        // Owns firm X, and is a Manager in firm A.
        User both = user("owner-manager", User.Role.OWNER, null);
        Shop own = shop("Own firm", both, Shop.Status.ACTIVE);
        member(firmA, both, FirmRole.MANAGER);
        List<String> before = settingsOfA();

        Map<String, Integer> answered = everySetting(both, true);
        assertThat(answered).allSatisfy((call, status) -> assertThat(status).as(call).isEqualTo(403));
        assertThat(settingsOfA()).isEqualTo(before);
    }

    @Test
    void settingsManageWithoutTheOwnerRole_opensNothing() throws Exception {
        // As if a Manager had been given SETTINGS_MANAGE: the routes ask for the OWNER role too.
        User manager = staff(FirmRole.MANAGER);
        List<SimpleGrantedAuthority> granted = new ArrayList<>();
        granted.add(new SimpleGrantedAuthority(Permission.FIRM_MEMBER.name()));
        granted.add(new SimpleGrantedAuthority("ROLE_MANAGER"));
        granted.add(new SimpleGrantedAuthority(Permission.SETTINGS_MANAGE.name()));
        RolePermissions.firmPermissionNames(User.Role.MANAGER).forEach(p -> granted.add(new SimpleGrantedAuthority(p)));
        var signedIn = new UsernamePasswordAuthenticationToken(
                new UserPrincipal(manager.getId(), firmA.getId(), "MANAGER", false), null, granted);
        List<String> before = settingsOfA();

        assertThat(status(mvc.perform(put("/api/v1/shop").with(authentication(signedIn))
                .contentType("application/json").content(json.writeValueAsString(Map.of("name", "Taken " + run)))).andReturn()))
                .isEqualTo(403);
        assertThat(status(mvc.perform(post("/api/v1/warehouses").with(authentication(signedIn))
                .contentType("application/json").content(json.writeValueAsString(Map.of("name", "Back room " + run)))).andReturn()))
                .isEqualTo(403);
        assertThat(status(mvc.perform(delete("/api/v1/media/shop-logo").with(authentication(signedIn))).andReturn()))
                .isEqualTo(403);
        assertThat(settingsOfA()).isEqualTo(before);
    }
}
