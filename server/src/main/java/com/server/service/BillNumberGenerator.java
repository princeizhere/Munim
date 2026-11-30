package com.server.service;

import com.server.repository.BillRepository;
import com.server.util.BusinessZone;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.List;

@Component
@RequiredArgsConstructor
public class BillNumberGenerator {

    private final BillRepository billRepository;

    @PersistenceContext
    private EntityManager entityManager;

    private static final DateTimeFormatter DATE_FMT = DateTimeFormatter.ofPattern("dd-MM-yy");

    /**
     * Generates a bill number: {DD-MM-YY}-{daily sequence}, e.g. 21-10-26-0003.
     * Short and readable; the internal shop id is not exposed, so the sequence is
     * counted per shop (numbers are unique within a shop).
     * <p>
     * The sequence comes from the {@code bill_sequences} counter: one UPDATE, or for the day's first
     * bill one atomic upsert. It only ever goes up (a deleted bill's number is never reused) and
     * concurrent bills can't get the same number — the counter row's lock makes
     * them take turns. Called inside the bill-creation transaction, so a bill that
     * fails to save gives its number back.
     * <p>
     * The day is India time ({@link BusinessZone}), named here rather than read from the JVM's
     * default (which ServerApplication sets to it), so a bill made after midnight in India is
     * numbered for that day whatever clock the server runs on. The number's date and its counter's
     * day are the same value, so they can never disagree; the database refuses a repeat within a
     * firm in any case ({@code uk_bills_shop_bill_number}).
     */
    public String generate(Long shopId) {
        LocalDate today = LocalDate.now(BusinessZone.ZONE);
        String prefix = today.format(DATE_FMT) + "-";

        // Any bill but the firm's first of the day: its counter is there already, one statement.
        List<?> bumped = entityManager.createNativeQuery("""
                UPDATE bill_sequences SET last_value = last_value + 1
                 WHERE shop_id = :shopId AND seq_date = :day
                RETURNING last_value
                """)
                .setParameter("shopId", shopId)
                .setParameter("day", today)
                .getResultList();
        if (!bumped.isEmpty()) return prefix + String.format("%04d", ((Number) bumped.get(0)).intValue());

        // First bill of the day for this shop: continue after any bills already
        // numbered today (made before the counter existed).
        Integer existingMax = billRepository.findMaxBillSequence(shopId, prefix);
        int firstValue = (existingMax != null ? existingMax : 0) + 1;

        Number next = (Number) entityManager.createNativeQuery("""
                INSERT INTO bill_sequences (shop_id, seq_date, last_value)
                VALUES (:shopId, :day, :firstValue)
                ON CONFLICT (shop_id, seq_date)
                DO UPDATE SET last_value = bill_sequences.last_value + 1
                RETURNING last_value
                """)
                .setParameter("shopId", shopId)
                .setParameter("day", today)
                .setParameter("firstValue", firstValue)
                .getSingleResult();

        return prefix + String.format("%04d", next.intValue());
    }
}
