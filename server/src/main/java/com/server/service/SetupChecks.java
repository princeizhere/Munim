package com.server.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowCallbackHandler;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Data problems the app can't fix by itself: left by the move to multiple firms
 * (docs: preflight and checks), or saved before emails, default
 * warehouses and customers' phone numbers were checked for repeats. Logged
 * at startup. The fix for a missed shop is a short manual SQL
 * (setting its owner); data.sql does the rest at the next start.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class SetupChecks {

    private final JdbcTemplate jdbc;

    /**
     * Every check in one statement, one round trip to the database. The first looks for firms with no owner, whatever their
     * status: while one is left, data.sql can't make shops.owner_user_id NOT NULL or drop
     * users.shop_id. The other three look for rows a unique index of data.sql
     * rules out, so they run only while that index is missing (data.sql skips it while such rows
     * exist); with the index there, Postgres doesn't read the table at all. Rows: the check (1, 2, 4, 5),
     * its sort key, the text.
     */
    private static final String CHECKS = """
            SELECT 1 AS k, id AS o, '#' || id || ' ' || name AS t FROM shops WHERE owner_user_id IS NULL
            UNION ALL
            SELECT 2, min(id), string_agg(email, ' / ' ORDER BY id) FROM users
             WHERE NOT EXISTS (SELECT 1 FROM pg_indexes WHERE schemaname = current_schema() AND indexname = 'uk_users_email_lower')
             GROUP BY lower(email) HAVING count(*) > 1
            UNION ALL
            SELECT 4, s.id, '#' || s.id || ' ' || s.name || ' (' || string_agg(w.name, ', ' ORDER BY w.id) || ')'
              FROM warehouses w JOIN shops s ON s.id = w.shop_id
             WHERE w.is_default
               AND NOT EXISTS (SELECT 1 FROM pg_indexes WHERE schemaname = current_schema() AND indexname = 'uk_warehouses_one_default')
             GROUP BY s.id, s.name HAVING count(*) > 1
            UNION ALL
            SELECT 5, s.id, '#' || s.id || ' ' || s.name || ': ' || k.phone || ' (' || string_agg(k.name, ', ' ORDER BY k.id) || ')'
              FROM (SELECT c.id, c.shop_id, c.name,
                           CASE WHEN d ~ '^91[0-9]{10}$' THEN substr(d, 3)
                                WHEN d ~ '^0[0-9]{10}$' THEN substr(d, 2) ELSE d END AS phone
                      FROM customers c, LATERAL (SELECT regexp_replace(c.phone, '[^0-9]', '', 'g') AS d) x
                     WHERE x.d <> '') k
              JOIN shops s ON s.id = k.shop_id
             WHERE NOT EXISTS (SELECT 1 FROM pg_indexes WHERE schemaname = current_schema() AND indexname = 'uk_customers_shop_phone')
             GROUP BY s.id, s.name, k.phone HAVING count(*) > 1
            ORDER BY k, o
            """;

    public List<String> warnings() {
        Map<Integer, List<String>> found = new HashMap<>();
        jdbc.query(CHECKS, (RowCallbackHandler) rs -> found.computeIfAbsent(rs.getInt(1), k -> new ArrayList<>()).add(rs.getString(3)));
        List<String> out = new ArrayList<>();
        List<String> ownerless = found.getOrDefault(1, List.of());
        if (!ownerless.isEmpty()) {
            out.add("Firms with no owner (nobody can manage them): " + String.join(", ", ownerless));
        }
        // These hold back a unique index data.sql adds once they're gone.
        List<String> sameEmail = found.getOrDefault(2, List.of());
        if (!sameEmail.isEmpty()) {
            out.add("Accounts whose emails differ only in capitals (signing in finds the one typed exactly; "
                    + "remove or rename the other): " + String.join(", ", sameEmail));
        }
        List<String> twoDefaults = found.getOrDefault(4, List.of());
        if (!twoDefaults.isEmpty()) {
            out.add("Firms with more than one default warehouse (set is_default to false on all but one; "
                    + "until then one default per firm isn't enforced): " + String.join(", ", twoDefaults));
        }
        // Phone numbers compared as CustomerService does (digits only, a 91 or 0 before ten digits dropped).
        List<String> samePhone = found.getOrDefault(5, List.of());
        if (!samePhone.isEmpty()) {
            out.add("Customers sharing a phone number in one firm (a search by that number finds one of them; "
                    + "merge them or change a number, until then one customer per number isn't enforced): "
                    + String.join("; ", samePhone));
        }
        return out;
    }

    /**
     * Stops the start while a quantity column is still a whole number: 2.5 kg would be saved as 3,
     * and bills, returns and stock would disagree for every firm. data.sql changes them (Decimal
     * quantities), and stops the start itself, with Postgres's reason, when it can't.
     */
    public void requireDecimalQuantities() {
        List<String> wholeOnly = jdbc.queryForList("""
                SELECT table_name || '.' || column_name FROM information_schema.columns
                 WHERE table_schema = current_schema()
                   AND (table_name, column_name) IN (
                         ('products', 'stock_quantity'), ('products', 'low_stock_threshold'),
                         ('warehouse_stock', 'quantity'), ('stock_history', 'quantity_change'),
                         ('stock_history', 'stock_before'), ('stock_history', 'stock_after'),
                         ('bill_items', 'quantity'), ('bill_items', 'returned_quantity'),
                         ('sale_return_items', 'quantity'), ('purchase_items', 'quantity'),
                         ('purchase_plans', 'quantity'))
                   AND NOT (data_type = 'numeric' AND numeric_precision = 12 AND numeric_scale = 3)
                 ORDER BY 1""", String.class);
        if (!wholeOnly.isEmpty()) {
            throw new IllegalStateException("Quantity columns not yet decimal, numeric(12,3), so the server won't "
                    + "start (2.5 kg would be saved as 3): " + String.join(", ", wholeOnly) + ". data.sql's Decimal "
                    + "quantities step changes them; run it by hand if it can't run at start-up.");
        }
    }

    public void logWarnings() {
        for (String w : warnings()) log.error("Setup check: {}", w);
    }
}
