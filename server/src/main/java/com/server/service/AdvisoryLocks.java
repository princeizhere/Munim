package com.server.service;

import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.springframework.stereotype.Component;

/**
 * A lock on a name, held until the caller's transaction ends (a Postgres advisory lock): a
 * second transaction asking for the same name waits for the first to commit or roll back.
 * Used where there's no row to lock yet: a retried save (same client request id) waits for
 * the first one and then finds what it saved, and two saves for one phone number take turns.
 */
@Component
public class AdvisoryLocks {

    @PersistenceContext
    private EntityManager entityManager;

    /** Waits for, then holds until the transaction ends, the lock named {@code key}. Call inside a transaction. */
    public void lock(String key) {
        entityManager.createNativeQuery("SELECT 1 FROM (SELECT pg_advisory_xact_lock(hashtextextended(:key, 0))) l")
                .setParameter("key", key)
                .getSingleResult();
    }

    /**
     * Adding or changing a firm's customer by phone number ({@code phone}: its 10 digits) takes
     * turns: two saves of one new number end up with one customer. data.sql backs it with a
     * unique index on (firm, phone).
     */
    public void lockCustomerPhone(Long shopId, String phone) {
        lock("customer-phone:" + shopId + ":" + phone);
    }
}
