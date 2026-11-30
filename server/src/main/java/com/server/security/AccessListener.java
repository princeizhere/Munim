package com.server.security;

import lombok.extern.slf4j.Slf4j;
import org.postgresql.PGConnection;
import org.postgresql.PGNotification;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.SmartLifecycle;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.Statement;

/**
 * Listens for access announcements ({@link AccessEvents}) on its own database
 * connection — not one from the pool — and evicts this server's
 * {@link AccessCache}. While the connection is down the cache is bypassed, so a
 * missed announcement can never leave stale access behind.
 * <p>
 * Needs a direct or session-mode Postgres connection (Supabase port 5432); the
 * transaction-mode pooler (6543) doesn't support LISTEN. If that's unavailable,
 * set {@code app.access.cache-enabled=false} and every request reads the database.
 * <p>
 * Through such a pooler LISTEN still answers OK, but the announcements never arrive. So the
 * listener only counts as up once a test notice, sent on a channel of its own through the app's
 * pool (as announcements are sent), has arrived, and it sends one again every
 * {@value #PING_EVERY_MS} ms: one that doesn't come within {@value #PROBE_WAIT_MS} ms takes it
 * down (the cache is bypassed) and it connects again.
 */
@Slf4j
@Component
public class AccessListener implements SmartLifecycle {

    private static final int POLL_MS = 5_000;
    private static final long PING_EVERY_MS = 30_000;
    private static final long PROBE_WAIT_MS = 10_000;

    private final AccessCache cache;
    private final ApplicationEventPublisher events;
    private final boolean enabled;
    private final String url;
    private final String username;
    private final String password;
    /** The app's pool, which the test notices go through. */
    private final JdbcTemplate jdbc;
    /** This server's own channel for its test notices: no other server listens on it. */
    private final String probeChannel = AccessEvents.CHANNEL + "_probe_" + Secrets.randomHex(6);

    private volatile boolean running;
    private Thread thread;

    public AccessListener(AccessCache cache, ApplicationEventPublisher events,
                          @Value("${app.access.cache-enabled:true}") boolean enabled,
                          @Value("${spring.datasource.url}") String url,
                          @Value("${spring.datasource.username:}") String username,
                          @Value("${spring.datasource.password:}") String password,
                          JdbcTemplate jdbc) {
        this.cache = cache;
        this.events = events;
        this.enabled = enabled;
        this.url = url;
        this.username = username;
        this.password = password;
        this.jdbc = jdbc;
    }

    @Override
    public void start() {
        if (!enabled || running) return;
        running = true;
        thread = new Thread(this::loop, "access-listener");
        thread.setDaemon(true);
        thread.start();
    }

    @Override
    public void stop() {
        running = false;
        if (thread != null) thread.interrupt();
        cache.listenerDown();
    }

    @Override
    public boolean isRunning() {
        return running;
    }

    private void loop() {
        long backoffMs = 1_000;
        while (running) {
            try (Connection conn = DriverManager.getConnection(url, username, password)) {
                conn.setAutoCommit(true);
                try (Statement st = conn.createStatement()) {
                    st.execute("LISTEN " + AccessEvents.CHANNEL);
                    st.execute("LISTEN " + probeChannel);
                }
                PGConnection pg = conn.unwrap(PGConnection.class);
                boolean up = false;
                long probeSent = probe();
                long lastPing = System.currentTimeMillis();

                while (running) {
                    PGNotification[] notes = pg.getNotifications(POLL_MS);
                    if (notes != null) {
                        for (PGNotification n : notes) {
                            if (probeChannel.equals(n.getName())) {
                                probeSent = 0;
                                if (!up) {
                                    up = true;
                                    cache.listenerUp();
                                    log.info("Access listener connected; access cache enabled");
                                    backoffMs = 1_000;
                                }
                                continue;
                            }
                            cache.handle(n.getParameter());
                            events.publishEvent(new AccessChangedEvent(n.getParameter()));
                        }
                    }
                    long now = System.currentTimeMillis();
                    if (probeSent != 0 && now - probeSent > PROBE_WAIT_MS) {
                        throw new IllegalStateException("its test notice didn't arrive in " + PROBE_WAIT_MS / 1000
                                + " s: announcements aren't reaching it (a transaction-mode pooler? Use the direct or"
                                + " session-mode port)");
                    }
                    if (now - lastPing > PING_EVERY_MS) {
                        // Detects a silently dropped connection (and keeps a pooler session alive).
                        try (Statement st = conn.createStatement()) {
                            st.execute("SELECT 1");
                        }
                        lastPing = now;
                        if (probeSent == 0) probeSent = probe();
                    }
                }
            } catch (Exception e) {
                cache.listenerDown();
                if (!running) return;
                log.warn("Access listener disconnected ({}); reading access from the database until it reconnects",
                        e.getMessage());
                try {
                    Thread.sleep(backoffMs);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    return;
                }
                backoffMs = Math.min(backoffMs * 2, 30_000);
            }
        }
    }

    /** Sends a test notice to this listener through the app's pool; returns when. */
    private long probe() {
        jdbc.execute((Connection c) -> {
            try (PreparedStatement ps = c.prepareStatement("SELECT pg_notify(?, '')")) {
                ps.setString(1, probeChannel);
                ps.execute();
            }
            return null;
        });
        return System.currentTimeMillis();
    }
}
