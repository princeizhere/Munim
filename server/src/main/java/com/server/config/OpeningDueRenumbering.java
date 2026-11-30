package com.server.config;

import com.server.model.ActivityAction;
import com.server.service.ActivityService;
import com.server.service.AdvisoryLocks;
import com.server.service.OpeningDueNumberGenerator;
import com.server.util.BusinessZone;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Gives the older opening dues Munim's own numbers, once (the owner, 30 Oct 2026: "It should not
 * take the bill number written on the paper. It should create a new bill number with our formula,
 * so that we always have the same bill number format"). Opening dues saved before 28 Oct 2026 kept
 * the paper's number as their number ("142", "Bill 88", or none at all). Each one whose number
 * isn't Munim's now gets one as a new one would ({@link OpeningDueNumberGenerator}):
 * OD-{its date, or the day it was saved in India when it has none}-{counter}, from the same
 * counter per firm and day, so it never takes a number already given. Within a firm and day they
 * go in the order they were saved (id), so a run is repeatable. The paper's number stays in
 * written_ref (copied there first when it isn't yet), so "Written as 142" and "Already in Munim"
 * keep working.
 * <p>
 * Runs at startup after {@link DataInitializer}, each firm in its own transaction: it takes the
 * firm's Import Dues lock, then the customers with such dues (in id order, as payments and imports
 * lock them), then the dues, so a save or payment at the same moment waits, and so does a second
 * server starting at once (which then finds nothing left). It gives up on a lock held over 10
 * seconds. A firm that fails is left as it was and tried again on the next start; once none is
 * left, the {@value #MARKER} marker goes in app_migrations and later starts do nothing. Each firm
 * renumbered gets one entry in its activity log, by "Munim", as Munim's other own jobs do.
 */
@Slf4j
@Component
@Order(3)
@RequiredArgsConstructor
public class OpeningDueRenumbering implements ApplicationRunner {

    static final String MARKER = "opening_dues_renumbered";
    /** Munim's own numbers, as data.sql's uk_opening_dues_shop_number knows them. */
    static final String MUNIM_NUMBER = "^OD-[0-9]{2}-[0-9]{2}-[0-9]{2}-[0-9]{4,}$";
    /** An opening due whose number isn't Munim's (the pattern is its one parameter). */
    private static final String NOT_MUNIMS = "(reference IS NULL OR reference !~ ?)";
    private static final ActivityService.Actor MUNIM = new ActivityService.Actor(null, "Munim", null);
    private static final DateTimeFormatter DMY = DateTimeFormatter.ofPattern("dd-MM-yy");

    private final JdbcTemplate jdbc;
    private final PlatformTransactionManager transactionManager;
    private final OpeningDueNumberGenerator numbers;
    private final AdvisoryLocks advisoryLocks;
    private final ActivityService activity;

    @Override
    public void run(ApplicationArguments args) {
        renumber();
    }

    /** Renumbers what's left (nothing once the marker is there); returns how many opening dues it renumbered. */
    public int renumber() {
        List<Long> firms;
        try {
            if (!jdbc.queryForList("SELECT 1 FROM app_migrations WHERE name = ?", Integer.class, MARKER).isEmpty()) {
                return 0;
            }
            firms = jdbc.queryForList("SELECT DISTINCT shop_id FROM customer_opening_dues WHERE " + NOT_MUNIMS
                    + " ORDER BY shop_id", Long.class, MUNIM_NUMBER);
        } catch (Exception e) {
            log.warn("Couldn't look for older opening dues to renumber ({}); trying again on the next start", e.getMessage());
            return 0;
        }
        TransactionTemplate perFirm = new TransactionTemplate(transactionManager);
        perFirm.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        int renumbered = 0;
        int failed = 0;
        for (Long shopId : firms) {
            try {
                Integer n = perFirm.execute(status -> renumberFirm(shopId));
                renumbered += n != null ? n : 0;
            } catch (Exception e) {
                failed++;
                log.warn("Couldn't give firm {}'s older opening dues Munim's numbers ({}); trying again on the next start",
                        shopId, e.getMessage());
            }
        }
        if (renumbered > 0) {
            log.info("Gave {} older opening dues Munim's numbers (OD-...) in {} firms", renumbered, firms.size() - failed);
        }
        if (failed == 0) {
            try {
                jdbc.update("INSERT INTO app_migrations (name) VALUES (?) ON CONFLICT (name) DO NOTHING", MARKER);
            } catch (Exception e) {
                log.warn("Couldn't note that older opening dues are renumbered ({}); looking again on the next start", e.getMessage());
            }
        }
        return renumbered;
    }

    private record Old(long id, LocalDate billDate, Instant createdAt) {
        /** The day its number is for: its own date, else the day it was saved, in India. */
        LocalDate day() {
            if (billDate != null) return billDate;
            return (createdAt != null ? createdAt : Instant.now()).atZone(BusinessZone.ZONE).toLocalDate();
        }
    }

    /** One firm's, in the caller's transaction: how many it renumbered (0 when another server just did them). */
    private int renumberFirm(Long shopId) {
        jdbc.execute("SET LOCAL lock_timeout = '10s'");
        advisoryLocks.lock("opening-dues-import:" + shopId);
        jdbc.queryForList("SELECT id FROM customers WHERE shop_id = ? AND id IN (SELECT customer_id FROM customer_opening_dues"
                + " WHERE shop_id = ? AND " + NOT_MUNIMS + ") ORDER BY id FOR UPDATE", Long.class, shopId, shopId, MUNIM_NUMBER);
        List<Old> old = jdbc.query("SELECT id, bill_date, created_at FROM customer_opening_dues WHERE shop_id = ? AND "
                        + NOT_MUNIMS + " ORDER BY id FOR UPDATE",
                (rs, i) -> {
                    Timestamp at = rs.getTimestamp("created_at");
                    return new Old(rs.getLong("id"), rs.getObject("bill_date", LocalDate.class), at != null ? at.toInstant() : null);
                },
                shopId, MUNIM_NUMBER);
        if (old.isEmpty()) return 0;

        Map<LocalDate, List<Old>> byDay = new TreeMap<>();
        for (Old d : old) byDay.computeIfAbsent(d.day(), k -> new ArrayList<>()).add(d);
        byDay.forEach((day, dues) -> {
            continueAfterNumbersGiven(shopId, day);
            List<String> given = numbers.generate(shopId, day, dues.size());
            List<Object[]> rows = new ArrayList<>(dues.size());
            for (int i = 0; i < dues.size(); i++) rows.add(new Object[]{given.get(i), dues.get(i).id()});
            // Both sides of SET read the row as it was: written_ref takes the old number when it has none.
            jdbc.batchUpdate("UPDATE customer_opening_dues SET written_ref = COALESCE(written_ref, NULLIF(btrim(reference), '')),"
                    + " reference = ? WHERE id = ?", rows);
        });
        activity.recordAs(MUNIM, shopId, ActivityAction.OPENING_DUES_RENUMBERED, "SHOP", shopId,
                "Opening dues renumbered to Munim's format: " + old.size(), List.of());
        return old.size();
    }

    /**
     * The day's counter is never behind a number already given that day. Every OD- number comes
     * from it, so this only matters for a row written by hand, but then the new numbers still
     * can't clash with it (uk_opening_dues_shop_number would refuse them).
     */
    private void continueAfterNumbersGiven(Long shopId, LocalDate day) {
        Integer highest = jdbc.queryForObject("SELECT max(substring(reference FROM '[0-9]+$')::int) FROM customer_opening_dues"
                        + " WHERE shop_id = ? AND reference LIKE ? AND reference ~ ?",
                Integer.class, shopId, "OD-" + day.format(DMY) + "-%", MUNIM_NUMBER);
        if (highest == null) return;
        jdbc.update("INSERT INTO opening_due_sequences (shop_id, seq_date, last_value) VALUES (?, ?, ?)"
                + " ON CONFLICT (shop_id, seq_date)"
                + " DO UPDATE SET last_value = GREATEST(opening_due_sequences.last_value, EXCLUDED.last_value)",
                shopId, day, highest);
    }
}
