package com.server.security;

import com.server.model.User;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Sign-in sessions ended by signing out. Every sign-in gets a session id (the
 * {@code sid} claim), and a hand-over to another of the app's addresses keeps it, so
 * signing out on one address ends the session on every address of that browser.
 * <ul>
 *   <li>Ended sessions are rows in {@code revoked_sessions}, kept until the session's
 *       last token would have expired anyway.</li>
 *   <li>Each one is announced like an access change ({@code x:<sid>}, {@link AccessEvents}),
 *       so every server stops accepting it at once.</li>
 *   <li>Answers are cached per sid: revoked until the session expires (a revocation never
 *       goes away), not revoked for 30 s while announcements arrive, and for only
 *       {@value #NOT_REVOKED_UNANNOUNCED_TTL_MS} ms while they can't (the access cache is
 *       off, or its listener is down). A sign-out on this server applies here at once
 *       either way; one on another server can take that long to reach this one.</li>
 * </ul>
 * Tokens from before session ids carry none; they're never revoked and run out on their own.
 * <p>
 * A password change or reset ends every session of the person at once instead
 * ({@link #endAllSessions}): no sid is needed for that.
 */
@Component
public class SessionRevocations {

    /** The announcement payload's prefix: {@code x:<sid>}. */
    public static final String PREFIX = "x:";

    private static final int MAX_SID = 64;
    private static final long NOT_REVOKED_TTL_MS = 30_000;
    /**
     * Without announcements a "not revoked" answer is kept only this long: a sign-out on
     * another server reaches this one within it, and a busy session reads the database
     * once per this long instead of on every request.
     */
    private static final long NOT_REVOKED_UNANNOUNCED_TTL_MS = 5_000;
    private static final int MAX_ENTRIES = 10_000;

    private record Entry(boolean revoked, long expiresAt) {}

    private final JdbcTemplate jdbc;
    private final AccessCache accessCache;
    private final AccessEvents accessEvents;
    /** How long a token lives (app.jwt.expiration). */
    private final long tokenLifetimeMs;

    private final Map<String, Entry> cache = new ConcurrentHashMap<>();
    private final AtomicLong generation = new AtomicLong();
    /** The access listener's connects and drops as of the last check; any new one clears the cache. */
    private volatile long listenerChangesSeen;

    public SessionRevocations(JdbcTemplate jdbc, AccessCache accessCache, AccessEvents accessEvents,
                              @Value("${app.jwt.expiration}") long tokenLifetimeMs) {
        this.jdbc = jdbc;
        this.accessCache = accessCache;
        this.accessEvents = accessEvents;
        this.tokenLifetimeMs = tokenLifetimeMs;
    }

    /** Whether the session was ended. A null sid (a token from before session ids) never is. */
    public boolean isRevoked(String sid) {
        if (sid == null || sid.isEmpty()) return false;
        // The listener dropped or reconnected since the last check: announcements may have been missed.
        long changes = accessCache.listenerChanges();
        if (changes != listenerChangesSeen) {
            listenerChangesSeen = changes;
            clear();
        }

        long now = System.currentTimeMillis();
        Entry hit = cache.get(sid);
        if (hit != null && hit.expiresAt() > now) return hit.revoked();

        long gen = generation.get();
        Instant expiresAt = load(sid);
        if (expiresAt != null) {
            remember(sid, new Entry(true, expiresAt.toEpochMilli()));
            return true;
        }
        // A check that raced a clear never puts its answer back.
        long ttl = accessCache.isCaching() ? NOT_REVOKED_TTL_MS : NOT_REVOKED_UNANNOUNCED_TTL_MS;
        if (generation.get() == gen) remember(sid, new Entry(false, now + ttl));
        return false;
    }

    /**
     * Ends the session: stores it, tidies expired rows, and announces it inside the
     * transaction, so other servers hear of it only once it's committed; this server
     * marks it right after commit.
     * <p>
     * The row is kept until the latest any of the session's tokens can expire: a full
     * token lifetime from now (a hand-over gives the session tokens newer than the one
     * signing out), or {@code tokenExpiresAt}, the signing-out token's own expiry, when
     * that is later. It is later only for a token made under a longer
     * {@code app.jwt.expiration} than today's, or by a server whose clock runs ahead;
     * without it the row would go first and that token would work again until it expires.
     */
    @Transactional
    public void revoke(String sid, Instant tokenExpiresAt) {
        if (sid == null || sid.isEmpty() || sid.length() > MAX_SID) return;
        Instant now = Instant.now();
        Instant latest = now.plusMillis(tokenLifetimeMs);
        Instant until = tokenExpiresAt != null && tokenExpiresAt.isAfter(latest) ? tokenExpiresAt : latest;
        jdbc.update("INSERT INTO revoked_sessions (sid, revoked_at, expires_at) VALUES (?, ?, ?) "
                + "ON CONFLICT (sid) DO NOTHING", sid, utc(now), utc(until));
        jdbc.update("DELETE FROM revoked_sessions WHERE expires_at < ?", utc(now));
        accessEvents.sessionRevoked(sid, () -> markRevoked(sid, until));
    }

    /**
     * Ends every session the person has, on every address and every server (a password
     * change or reset): tokens issued before the returned moment are signed out (see
     * {@link AccessCache.UserAccess#accepts}). Call it inside the transaction that saves
     * {@code user}, which must be managed: the change is saved with it, and announced
     * like an access change once committed.
     * <p>
     * A token's issue time is kept to the second, so the moment is the next whole second:
     * every token from the change's own second or earlier is refused. A token for the
     * device that stays signed in is issued at that moment (JwtTokenProvider).
     * <p>
     * Each change moves the moment on, at least a second past the last one, so a second
     * change in the same second still signs out the token the first one issued. Set in
     * the database, which makes two changes at once take turns (the row stays locked
     * until commit).
     */
    @Transactional
    public Instant endAllSessions(User user) {
        Instant next = Instant.now().truncatedTo(ChronoUnit.SECONDS).plusSeconds(1);
        Instant validFrom = jdbc.queryForObject("UPDATE users SET sessions_valid_from ="
                + " GREATEST(?, sessions_valid_from + interval '1 second') WHERE id = ? RETURNING sessions_valid_from",
                (rs, i) -> rs.getTimestamp(1).toInstant(), utc(next), user.getId());
        user.setSessionsValidFrom(validFrom);
        accessEvents.userChanged(user.getId());
        return validFrom;
    }

    /** A session ended on another server (or this one, through the listener). */
    @EventListener
    public void onAccessChanged(AccessChangedEvent event) {
        String p = event.payload();
        if (p == null || !p.startsWith(PREFIX)) return;
        String sid = p.substring(PREFIX.length());
        if (sid.isEmpty() || sid.length() > MAX_SID) return;
        // The payload has no expiry: no token of the session outlives a full lifetime from now.
        markRevoked(sid, Instant.now().plusMillis(tokenLifetimeMs));
    }

    private void markRevoked(String sid, Instant until) {
        remember(sid, new Entry(true, until.toEpochMilli()));
    }

    /** Stores an answer; a revoked one always wins over not revoked, whatever order they land in. */
    private void remember(String sid, Entry entry) {
        if (cache.size() >= MAX_ENTRIES) clear();
        cache.compute(sid, (k, old) -> {
            if (old == null) return entry;
            if (old.revoked() && !entry.revoked()) return old;
            if (old.revoked() && old.expiresAt() > entry.expiresAt()) return old;
            return entry;
        });
    }

    private void clear() {
        generation.incrementAndGet();
        cache.clear();
    }

    /** The revocation's expiry, or null when the session wasn't ended. */
    private Instant load(String sid) {
        List<OffsetDateTime> rows = jdbc.query("SELECT expires_at FROM revoked_sessions WHERE sid = ?",
                (rs, i) -> rs.getObject(1, OffsetDateTime.class), sid);
        return rows.isEmpty() || rows.get(0) == null ? null : rows.get(0).toInstant();
    }

    private static OffsetDateTime utc(Instant instant) {
        return instant.atOffset(ZoneOffset.UTC);
    }
}
