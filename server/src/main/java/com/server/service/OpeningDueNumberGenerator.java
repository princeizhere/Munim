package com.server.service;

import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import jakarta.persistence.Query;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.SortedMap;
import java.util.TreeMap;

/**
 * Numbers for opening dues (Import Dues), in the bills' style with a series of their own:
 * OD-{DD-MM-YY}-{sequence}, e.g. OD-02-09-26-0001. The date is the opening due's own date, or
 * the day it's saved when it has none; the sequence is counted per shop and day, as bill numbers
 * are (BillNumberGenerator), so numbers are unique within a shop. "OD-" keeps them apart from bill
 * numbers at a glance, and the counter is its own table ({@code opening_due_sequences}), so an
 * opening due never takes or skips a bill number.
 * <p>
 * The sequence comes from one atomic upsert, as for bills: it only ever goes up (a deleted opening
 * due's number is never reused) and two saves at once can't get the same numbers, because the
 * upsert's row lock makes them take turns. Called inside the save's transaction, so numbers given
 * to a save that fails go back. Unlike bills there are no older numbers to continue after: no
 * opening due had one of these before the counter existed. Opening dues saved before it (with the
 * paper's number as theirs) get theirs from it too, once (OpeningDueRenumbering).
 */
@Component
public class OpeningDueNumberGenerator {

    static final String PREFIX = "OD-";
    private static final DateTimeFormatter DATE_FMT = DateTimeFormatter.ofPattern("dd-MM-yy");

    @PersistenceContext
    private EntityManager entityManager;

    /** {@code count} numbers in a row for the shop's opening dues of {@code day}, taken in one go. */
    public List<String> generate(Long shopId, LocalDate day, int count) {
        if (count <= 0) return List.of();
        return generate(shopId, new TreeMap<>(Map.of(day, count))).get(day);
    }

    /**
     * For each day, its count of numbers in a row, every day in one statement: a dues register's
     * lines can have hundreds of dates, and a statement per day took a round trip each. In day order,
     * so two saves take the days' counters in the same order.
     */
    public Map<LocalDate, List<String>> generate(Long shopId, SortedMap<LocalDate, Integer> counts) {
        Map<LocalDate, List<String>> out = new HashMap<>();
        counts.values().removeIf(c -> c <= 0);
        if (counts.isEmpty()) return out;
        StringBuilder values = new StringBuilder();
        for (int k = 0; k < counts.size(); k++) {
            values.append(k == 0 ? "" : ", ").append("(:shopId, :day").append(k).append(", :count").append(k).append(")");
        }
        Query upsert = entityManager.createNativeQuery("INSERT INTO opening_due_sequences (shop_id, seq_date, last_value)"
                + " VALUES " + values + " ON CONFLICT (shop_id, seq_date)"
                + " DO UPDATE SET last_value = opening_due_sequences.last_value + EXCLUDED.last_value"
                + " RETURNING seq_date, last_value").setParameter("shopId", shopId);
        int k = 0;
        for (Map.Entry<LocalDate, Integer> e : counts.entrySet()) {
            upsert.setParameter("day" + k, e.getKey()).setParameter("count" + k, e.getValue());
            k++;
        }
        @SuppressWarnings("unchecked")
        List<Object[]> rows = upsert.getResultList();
        for (Object[] row : rows) {
            LocalDate day = row[0] instanceof java.sql.Date d ? d.toLocalDate() : (LocalDate) row[0];
            int last = ((Number) row[1]).intValue();
            int count = counts.get(day);
            String prefix = PREFIX + day.format(DATE_FMT) + "-";
            List<String> numbers = new ArrayList<>(count);
            for (int n = last - count + 1; n <= last; n++) numbers.add(prefix + String.format("%04d", n));
            out.put(day, numbers);
        }
        return out;
    }
}
