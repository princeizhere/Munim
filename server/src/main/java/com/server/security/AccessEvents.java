package com.server.security;

import lombok.RequiredArgsConstructor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.sql.PreparedStatement;

/**
 * Announces a change that affects who can open which firm. Call it inside the
 * transaction that makes the change:
 * <ul>
 *   <li>the NOTIFY joins that transaction, so Postgres delivers it to every
 *       server's {@link AccessListener} only when the change commits (and never
 *       if it rolls back);</li>
 *   <li>this server also evicts right after commit, without waiting for its
 *       listener.</li>
 * </ul>
 * Never evict before commit: a request landing in between would cache the old state.
 */
@Component
@RequiredArgsConstructor
public class AccessEvents {

    public static final String CHANNEL = "munim_access";

    private final JdbcTemplate jdbc;
    private final AccessCache cache;
    private final ApplicationEventPublisher events;

    /** A person's firms, role or on/off state changed. */
    public void userChanged(Long userId) {
        publish("u:" + userId, () -> cache.evictUser(userId));
    }

    /**
     * A firm's status or subscription changed — affects its owner and every member — or what its
     * web address shows anyone (its name, logo, catalogue switch: FirmHostResolver's cache).
     */
    public void shopChanged(Long shopId) {
        publish("s:" + shopId, () -> {
            cache.evictShop(shopId);
            events.publishEvent(new FirmHostsChangedEvent());
        });
    }

    public void allChanged() {
        publish("all", cache::evictAll);
    }

    /**
     * A sign-in session ended ({@code x:<sid>}): every server stops accepting its tokens.
     * {@code markLocally} runs here after commit, as the evictions do.
     */
    public void sessionRevoked(String sid, Runnable markLocally) {
        publish(SessionRevocations.PREFIX + sid, markLocally);
    }

    private void publish(String payload, Runnable localEvict) {
        jdbc.execute((java.sql.Connection c) -> {
            try (PreparedStatement ps = c.prepareStatement("SELECT pg_notify(?, ?)")) {
                ps.setString(1, CHANNEL);
                ps.setString(2, payload);
                ps.execute();
            }
            return null;
        });
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    localEvict.run();
                }
            });
        } else {
            localEvict.run();
        }
    }
}
