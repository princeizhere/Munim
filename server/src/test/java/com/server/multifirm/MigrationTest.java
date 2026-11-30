package com.server.multifirm;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.datasource.init.ScriptUtils;

import javax.sql.DataSource;
import java.sql.Connection;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

/**
 * The end of the move to multiple firms in data.sql (step 7), on data shaped like before it: the old
 * single-firm column {@code users.shop_id} still there, shops with no owner set, people linked to a
 * firm by that column only. And data.sql's other repairs of old rows.
 */
class MigrationTest extends MultiFirmTestBase {

    @Autowired private DataSource dataSource;
    @Autowired private com.server.service.SetupChecks setupChecks;

    private void runDataSql() throws Exception {
        try (Connection c = dataSource.getConnection()) {
            ScriptUtils.executeSqlScript(c, new ClassPathResource("data.sql"));
        }
    }

    /** A firm of this test's owner, made outside the app. */
    private long oldShop(String name, String status) {
        return jdbc.queryForObject("INSERT INTO shops (name, status, owner_user_id, created_at) VALUES (?, ?, ?, now()) RETURNING id",
                Long.class, name + " " + run, status, owner.getId());
    }

    private long oldUser(String name, String role, Boolean active) {
        return jdbc.queryForObject("""
                INSERT INTO users (name, email, password_hash, role, is_active, created_at, updated_at)
                VALUES (?, ?, 'x', ?, ?, now(), now()) RETURNING id""",
                Long.class, name, name + "-" + run + "@old.local", role, active);
    }

    /** The two columns as they were before step 7: users.shop_id there, shops.owner_user_id nullable. */
    private void columnsBeforeStepSeven() {
        jdbc.execute("ALTER TABLE users ADD COLUMN IF NOT EXISTS shop_id bigint CONSTRAINT fkbadc51v95q4hmcfflt8g3yfck REFERENCES shops");
        jdbc.execute("ALTER TABLE shops ALTER COLUMN owner_user_id DROP NOT NULL");
    }

    private long ownerlessShop(String name) {
        return jdbc.queryForObject("INSERT INTO shops (name, status, created_at) VALUES (?, 'ACTIVE', now()) RETURNING id",
                Long.class, name + " " + run);
    }

    /** Someone an older build saved: their firm in users.shop_id only. */
    private long legacyUser(String name, String role, long shopId, Boolean active) {
        long id = oldUser(name, role, active);
        jdbc.update("UPDATE users SET shop_id = ? WHERE id = ?", shopId, id);
        return id;
    }

    private boolean column(String table, String column) {
        return jdbc.queryForObject("SELECT count(*) FROM information_schema.columns WHERE table_schema = current_schema()"
                + " AND table_name = ? AND column_name = ?", Long.class, table, column) > 0;
    }

    private boolean ownerRequired() {
        return "NO".equals(jdbc.queryForObject("SELECT is_nullable FROM information_schema.columns WHERE table_schema"
                + " = current_schema() AND table_name = 'shops' AND column_name = 'owner_user_id'", String.class));
    }

    private List<Map<String, Object>> membersOf(long shopId) {
        return jdbc.queryForList("SELECT user_id, role FROM shop_members WHERE shop_id = ? ORDER BY user_id", shopId);
    }

    @Test
    void whatOnlyTheOldColumnSaysMoves_thenItGoes_andRemovedAccessStaysRemoved() throws Exception {
        columnsBeforeStepSeven();
        long shop = ownerlessShop("Old Shop");
        long blank = ownerlessShop("Blank Status");
        jdbc.update("UPDATE shops SET status = NULL WHERE id = ?", blank);
        long inactiveOwner = legacyUser("old-owner-inactive", "OWNER", shop, false);
        long realOwner = legacyUser("old-owner", "OWNER", shop, true);
        long secondOwner = legacyUser("old-owner-2", "OWNER", shop, true);
        long nullActiveOwner = legacyUser("old-owner-null", "OWNER", shop, null);
        long oldCashier = legacyUser("old-cashier", "CASHIER", shop, true);
        long blankOwner = legacyUser("blank-owner", "OWNER", blank, true);
        long platform = legacyUser("old-platform", "SUPER_ADMIN", shop, true);
        // In firm A (its owner set) by the old column only: never given or taken access since.
        long linkedOnly = legacyUser("linked-only", "CASHIER", firmA.getId(), true);
        // Taken off firm A by its owner, the old column still naming it: stays off.
        long removed = legacyUser("removed", "CASHIER", firmA.getId(), true);
        jdbc.update("UPDATE users SET owner_id = ? WHERE id = ?", owner.getId(), removed);

        runDataSql();

        // The earliest ACTIVE owner owns the shop (not the inactive or blank one).
        assertThat(jdbc.queryForObject("SELECT owner_user_id FROM shops WHERE id = ?", Long.class, shop)).isEqualTo(realOwner);
        assertThat(jdbc.queryForObject("SELECT status FROM shops WHERE id = ?", String.class, blank)).isEqualTo("ACTIVE");
        assertThat(jdbc.queryForObject("SELECT owner_user_id FROM shops WHERE id = ?", Long.class, blank)).isEqualTo(blankOwner);

        // Everyone else becomes a member with their role, another owner account as a Manager, working for the owner.
        List<Map<String, Object>> rows = membersOf(shop);
        assertThat(rows).extracting(r -> ((Number) r.get("user_id")).longValue())
                .containsExactly(inactiveOwner, secondOwner, nullActiveOwner, oldCashier);
        assertThat(rows).extracting(r -> r.get("role")).containsExactly("MANAGER", "MANAGER", "MANAGER", "CASHIER");
        assertThat(jdbc.queryForObject("SELECT owner_id FROM users WHERE id = ?", Long.class, oldCashier)).isEqualTo(realOwner);
        assertThat(jdbc.queryForObject("SELECT role FROM shop_members WHERE shop_id = ? AND user_id = ?", String.class,
                firmA.getId(), linkedOnly)).isEqualTo("CASHIER");
        assertThat(jdbc.queryForObject("SELECT owner_id FROM users WHERE id = ?", Long.class, linkedOnly)).isEqualTo(owner.getId());
        assertThat(jdbc.queryForObject("SELECT count(*) FROM shop_members WHERE user_id = ?", Long.class, removed)).isZero();

        // The platform admin is never a member.
        assertThat(jdbc.queryForObject("SELECT count(*) FROM shop_members WHERE user_id = ?", Long.class, platform)).isZero();
        assertThat(jdbc.queryForObject("SELECT owner_id FROM users WHERE id = ?", Long.class, platform)).isNull();

        // The old column is gone, and every firm must have its owner.
        assertThat(column("users", "shop_id")).isFalse();
        assertThat(ownerRequired()).isTrue();

        // Restart: nothing changes, and access removed in between stays removed.
        jdbc.update("DELETE FROM shop_members WHERE user_id = ?", oldCashier);
        runDataSql();
        runDataSql();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM shop_members WHERE user_id = ?", Long.class, oldCashier)).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM shop_members WHERE shop_id = ?", Long.class, shop)).isEqualTo(3);
    }

    @Test
    void aFirmNobodyCanOwn_keepsTheOldColumnUntilItHasAnOwner() throws Exception {
        columnsBeforeStepSeven();
        long orphan = ownerlessShop("Nobody's");
        long stranded = legacyUser("stranded", "CASHIER", orphan, true);
        legacyUser("switched-off-owner", "OWNER", orphan, false);
        try {
            runDataSql();
            // Nothing is lost: the column stays (it still says who works there), and the owner can't be required yet.
            assertThat(column("users", "shop_id")).isTrue();
            assertThat(ownerRequired()).isFalse();
            assertThat(jdbc.queryForObject("SELECT shop_id FROM users WHERE id = ?", Long.class, stranded)).isEqualTo(orphan);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM shop_members WHERE user_id = ?", Long.class, stranded)).isZero();
            assertThat(setupChecks.warnings()).anyMatch(w -> w.startsWith("Firms with no owner") && w.contains("Nobody's " + run));

            // The Munim team sets its owner by hand: the next start finishes.
            jdbc.update("UPDATE shops SET owner_user_id = ? WHERE id = ?", owner.getId(), orphan);
            runDataSql();
            assertThat(membersOf(orphan)).extracting(r -> r.get("role")).containsExactly("CASHIER", "MANAGER");
            assertThat(column("users", "shop_id")).isFalse();
            assertThat(ownerRequired()).isTrue();
        } finally {
            // Never leave the shared test database half-way.
            jdbc.update("UPDATE shops SET owner_user_id = ? WHERE id = ? AND owner_user_id IS NULL", owner.getId(), orphan);
            runDataSql();
        }
    }

    @Test
    void statusRulesStillRefuseUnknownValues() {
        Long id = firmA.getId();
        org.junit.jupiter.api.Assertions.assertThrows(Exception.class,
                () -> jdbc.update("UPDATE shops SET status = 'BOGUS' WHERE id = ?", id));
        jdbc.update("UPDATE shops SET status = 'CLOSED' WHERE id = ?", id);
        jdbc.update("UPDATE shops SET status = 'ACTIVE' WHERE id = ?", id);
    }

    private String email(long userId) {
        return jdbc.queryForObject("SELECT email FROM users WHERE id = ?", String.class, userId);
    }

    private boolean emailIndexExists() {
        return jdbc.queryForObject("SELECT to_regclass('uk_users_email_lower') IS NOT NULL", Boolean.class);
    }

    private Long subscription(long shopId, String status, String expiresAtSql) {
        return jdbc.queryForObject("INSERT INTO subscriptions (shop_id, plan_id, status, started_at, expires_at) "
                        + "VALUES (?, (SELECT id FROM plans WHERE code = 'BUSINESS'), ?, now(), " + expiresAtSql + ") RETURNING id",
                Long.class, shopId, status);
    }

    private java.time.Instant expiresAt(long subscriptionId) {
        java.sql.Timestamp t = jdbc.queryForObject("SELECT expires_at FROM subscriptions WHERE id = ?", java.sql.Timestamp.class, subscriptionId);
        return t == null ? null : t.toInstant();
    }

    @Test
    void emailsAreLoweredOnce_andTheirIndexWaitsForAccountsThatWouldClash() throws Exception {
        jdbc.execute("DROP INDEX IF EXISTS uk_users_email_lower");
        Long twin = null;
        try {
            long solo = oldUser("Solo-Mixed", "OWNER", true);
            long first = oldUser("Twin", "OWNER", true);
            twin = oldUser("twin", "OWNER", true); // the same email, but for its capitals
            jdbc.update("DELETE FROM app_migrations WHERE name = 'users_email_lower'");
            runDataSql();

            assertThat(email(solo)).isEqualTo("solo-mixed-" + run + "@old.local");
            // Lowering this one would clash with the other account: both stay, and the start goes on.
            assertThat(email(first)).isEqualTo("Twin-" + run + "@old.local");
            assertThat(email(twin)).isEqualTo("twin-" + run + "@old.local");
            assertThat(emailIndexExists()).isFalse();
            assertThat(setupChecks.warnings()).anyMatch(w -> w.contains("Twin-" + run + "@old.local"));

            // Once the admin has sorted it out, the next start adds the index.
            jdbc.update("DELETE FROM users WHERE id = ?", twin);
            twin = null;
            runDataSql();
            assertThat(emailIndexExists()).isTrue();
        } finally {
            if (twin != null) jdbc.update("DELETE FROM users WHERE id = ?", twin);
            runDataSql();
        }
    }

    @Test
    void aProductWithNoIncompleteFlag_isBackFilled_andCanBeEdited() throws Exception {
        long id = jdbc.queryForObject("""
                INSERT INTO products (name, selling_price, shop_id, stock_quantity, is_active, version, created_at, updated_at)
                VALUES (?, 10, ?, 0, true, 0, now(), now()) RETURNING id""", Long.class, "Raw " + run, firmA.getId());
        assertThat(jdbc.queryForObject("SELECT is_incomplete FROM products WHERE id = ?", Boolean.class, id)).isNull();
        // Saved as it is (no crash), and the next start fills the flag in.
        assertThat(call(owner, firmA, put("/api/v1/products/" + id), Map.of("name", "Raw " + run, "sellingPrice", 12))
                .getResponse().getStatus()).isEqualTo(200);
        jdbc.update("UPDATE products SET is_incomplete = NULL WHERE id = ?", id);
        runDataSql();
        assertThat(jdbc.queryForObject("SELECT is_incomplete FROM products WHERE id = ?", Boolean.class, id)).isFalse();
    }
}
