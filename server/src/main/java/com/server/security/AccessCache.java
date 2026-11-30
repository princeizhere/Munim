package com.server.security;

import com.server.model.Shop;
import com.server.model.User;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Component;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Predicate;

/**
 * Who a user is and which firms they may open — everything {@link JwtAuthFilter}
 * needs, from one query rooted at {@code users} (so it also answers for a person
 * with no firms, and for the platform admin).
 *
 * <p>Removing access must work on the very next request, on every server. So:
 * <ul>
 *   <li>changes are announced with Postgres NOTIFY inside their own transaction
 *       ({@link AccessEvents}), which Postgres delivers only on commit, to every
 *       server's {@link AccessListener};</li>
 *   <li>a counter goes up on every eviction, and a lookup only stores its result
 *       if the counter didn't move — a lookup that raced a change can answer its
 *       own request but never put old data back;</li>
 *   <li>while a server's listener is down it can miss announcements, so it skips
 *       the cache and reads the database on every request.</li>
 * </ul>
 * Whether a firm is open is decided per request from the cached facts: a running (ACTIVE) firm
 * is open. The TTL is a backstop.
 */
@Component
public class AccessCache {

    /**
     * One firm the user can reach: as its owner, or as a member with a role.
     * {@code mainOwner}: they made it ({@code shops.owner_user_id}); another owner (an OWNER membership,
     * 16 Nov 2026) isn't. {@code customRoleName} and {@code customPermissions}: with the owner's own role
     * (CUSTOM), its name and its permissions; otherwise null and empty.
     */
    public record FirmAccess(Long shopId, User.Role role, Shop.Status shopStatus, boolean mainOwner,
                             String customRoleName, List<String> customPermissions) {
        /** An owner of this firm, the main one or another: everything in the firm. */
        public boolean isOwner() {
            return role == User.Role.OWNER;
        }

        /** The owner who made the firm. Another owner has all the rest. */
        public boolean isMainOwner() {
            return mainOwner && role == User.Role.OWNER;
        }

        /** Another owner: an OWNER membership, not the one who made the firm. */
        public boolean isOtherOwner() {
            return !mainOwner && role == User.Role.OWNER;
        }

        /** The firm permissions they hold here: their role's, or their own role's ticked ones. */
        public List<String> permissionNames() {
            if (role == User.Role.CUSTOM) return customPermissions != null ? customPermissions : List.of();
            return RolePermissions.firmPermissionNames(role);
        }

        /** The role's name as people read it: an own role's name, else null (the app labels the built-in ones). */
        public String roleName() {
            return role == User.Role.CUSTOM ? customRoleName : null;
        }

        /** What the activity log keeps as their role here: an own role's name, else the role's code. */
        public String actorRole() {
            if (role == null) return null;
            return role == User.Role.CUSTOM && customRoleName != null && !customRoleName.isBlank() ? customRoleName : role.name();
        }
    }

    /**
     * {@code sessionsValidFrom}: tokens issued before it are signed out (a password change or reset); null = none.
     * {@code name}: as the activity log shows them (ActivityService), so a save doesn't read it again.
     */
    public record UserAccess(Long userId, boolean active, User.Role accountRole, List<FirmAccess> firms,
                             Instant sessionsValidFrom, String name) {
        public boolean isSuperAdmin() {
            return accountRole == User.Role.SUPER_ADMIN;
        }

        /** Whether a token issued at {@code issuedAt} still signs the person in. */
        public boolean accepts(Instant issuedAt) {
            return sessionsValidFrom == null || (issuedAt != null && !issuedAt.isBefore(sessionsValidFrom));
        }

        /** Made a firm (its main owner). Another firm's other owner doesn't count. */
        public boolean ownsAnyFirm() {
            return firms.stream().anyMatch(FirmAccess::isMainOwner);
        }

        public Optional<FirmAccess> firm(Long shopId) {
            return firms.stream().filter(f -> f.shopId().equals(shopId)).findFirst();
        }
    }

    private record Entry(UserAccess access, long expiresAt) {}

    private static final long TTL_MS = 60_000;
    private static final int MAX_ENTRIES = 10_000;

    private static final String LOAD_SQL = """
            SELECT u.id, u.is_active, u.role, u.name,
                   EXTRACT(EPOCH FROM u.sessions_valid_from) AS valid_from_epoch,
                   f.shop_id, f.firm_role, s.status AS shop_status,
                   f.main_owner, f.custom_name, f.custom_permissions
              FROM users u
              LEFT JOIN LATERAL (
                    SELECT s1.id AS shop_id, 'OWNER' AS firm_role, true AS main_owner,
                           CAST(NULL AS text) AS custom_name, CAST(NULL AS text) AS custom_permissions
                      FROM shops s1 WHERE s1.owner_user_id = u.id
                    UNION ALL
                    SELECT m.shop_id, m.role, false, r.name, r.permissions
                      FROM shop_members m LEFT JOIN staff_roles r ON r.id = m.custom_role_id
                     WHERE m.user_id = u.id
              ) f ON true
              LEFT JOIN shops s ON s.id = f.shop_id
             WHERE u.id = :userId
            """;

    private final NamedParameterJdbcTemplate jdbc;
    private final boolean enabled;

    private final Map<Long, Entry> cache = new ConcurrentHashMap<>();
    private final AtomicLong generation = new AtomicLong();
    /** Set by {@link AccessListener}; until it's listening, every lookup reads the database. */
    private volatile boolean listenerHealthy = false;
    /** Goes up each time the listener connects or drops: announcements may have been missed around it. */
    private final AtomicLong listenerChanges = new AtomicLong();

    public AccessCache(NamedParameterJdbcTemplate jdbc,
                       @Value("${app.access.cache-enabled:true}") boolean enabled) {
        this.jdbc = jdbc;
        this.enabled = enabled;
    }

    /** @return the user's access, or {@code null} if no such user exists. */
    public UserAccess get(Long userId) {
        if (!enabled || !listenerHealthy) return load(userId);

        long now = System.currentTimeMillis();
        Entry cached = cache.get(userId);
        if (cached != null && cached.expiresAt() > now) return cached.access();

        long gen = generation.get();
        UserAccess fresh = load(userId);
        if (fresh == null) {
            cache.remove(userId);
            return null;
        }
        if (generation.get() == gen) {
            if (cache.size() >= MAX_ENTRIES) cache.clear();
            Entry entry = new Entry(fresh, now + TTL_MS);
            cache.put(userId, entry);
            // An eviction that landed between the check and the put must win.
            if (generation.get() != gen) cache.remove(userId, entry);
        }
        return fresh;
    }

    /** Whether the user may work in this firm right now: it's running (ACTIVE). */
    public boolean isOpen(FirmAccess firm, Instant now) {
        return isActive(firm);
    }

    /** Firms the user can open now: owned firms first, then memberships, each by firm id. */
    public List<FirmAccess> openFirms(UserAccess access, Instant now) {
        return firmsWhere(access, f -> isOpen(f, now));
    }

    /**
     * Firms whose staff the user looks after besides their own (a main owner's are theirs anyway), and
     * can open now: where they're Manager, or another owner.
     */
    public List<FirmAccess> managedFirms(UserAccess access, Instant now) {
        return firmsWhere(access, f -> (f.role() == User.Role.MANAGER || f.isOtherOwner()) && isOpen(f, now));
    }

    /** Whether the user manages staff (STAFF_MANAGE): they own a firm, or manage one they can open. */
    public boolean managesStaff(UserAccess access, Instant now) {
        return access.ownsAnyFirm() || !managedFirms(access, now).isEmpty();
    }

    private static List<FirmAccess> firmsWhere(UserAccess access, Predicate<FirmAccess> test) {
        return access.firms().stream()
                .filter(test)
                .sorted(Comparator.comparing((FirmAccess f) -> !f.isMainOwner()).thenComparing(FirmAccess::shopId))
                .toList();
    }

    private static boolean isActive(FirmAccess firm) {
        return (firm.shopStatus() != null ? firm.shopStatus() : Shop.Status.ACTIVE) == Shop.Status.ACTIVE;
    }

    public void evictUser(Long userId) {
        generation.incrementAndGet();
        cache.remove(userId);
    }

    public void evictShop(Long shopId) {
        generation.incrementAndGet();
        cache.entrySet().removeIf(e -> e.getValue().access().firm(shopId).isPresent());
    }

    public void evictAll() {
        generation.incrementAndGet();
        cache.clear();
    }

    /**
     * Applies an announcement payload: {@code u:<userId>}, {@code s:<shopId>} or {@code all}.
     * A signed-out session ({@code x:<sid>}, see SessionRevocations) changes no one's access,
     * and sign-outs are frequent, so it clears nothing.
     */
    public void handle(String payload) {
        if (payload == null) {
            evictAll();
            return;
        }
        if (payload.startsWith(SessionRevocations.PREFIX)) return;
        try {
            if (payload.startsWith("u:")) evictUser(Long.parseLong(payload.substring(2)));
            else if (payload.startsWith("s:")) evictShop(Long.parseLong(payload.substring(2)));
            else evictAll();
        } catch (NumberFormatException e) {
            evictAll();
        }
    }

    /** Whether lookups are being served from the cache (listener connected and cache enabled). */
    public boolean isCaching() {
        return enabled && listenerHealthy;
    }

    /**
     * How many times the listener has connected or dropped. Other caches that rely on
     * the announcements (FirmHostResolver) clear themselves when it moves, as this one
     * does in {@link #listenerUp()} and {@link #listenerDown()}.
     */
    public long listenerChanges() {
        return listenerChanges.get();
    }

    void listenerUp() {
        evictAll();
        listenerChanges.incrementAndGet();
        listenerHealthy = true;
    }

    void listenerDown() {
        listenerHealthy = false;
        listenerChanges.incrementAndGet();
        evictAll();
    }

    private UserAccess load(Long userId) {
        List<Row> rows = jdbc.query(LOAD_SQL, new MapSqlParameterSource("userId", userId), AccessCache::row);
        if (rows.isEmpty()) return null;
        Row first = rows.get(0);
        List<FirmAccess> firms = new ArrayList<>();
        for (Row r : rows) {
            if (r.shopId == null) continue;
            User.Role role = parse(User.Role.class, r.firmRole);
            // An own role whose row is gone (can't happen: deleting one in use is refused) holds nothing.
            List<String> custom = role == User.Role.CUSTOM ? RolePermissions.customPermissionNames(r.customPermissions) : List.of();
            firms.add(new FirmAccess(r.shopId, role, parse(Shop.Status.class, r.shopStatus),
                    r.mainOwner, role == User.Role.CUSTOM ? r.customName : null, custom));
        }
        return new UserAccess(first.userId, first.active, parse(User.Role.class, first.role), List.copyOf(firms),
                first.sessionsValidFrom, first.name);
    }

    private record Row(Long userId, boolean active, String role, String name, Instant sessionsValidFrom, Long shopId,
                       String firmRole, String shopStatus, boolean mainOwner, String customName,
                       String customPermissions) {}

    private static Row row(ResultSet rs, int i) throws SQLException {
        long shopId = rs.getLong("shop_id");
        Long shop = rs.wasNull() ? null : shopId;
        return new Row(rs.getLong("id"), rs.getBoolean("is_active"), rs.getString("role"), rs.getString("name"),
                epoch(rs, "valid_from_epoch"), shop,
                rs.getString("firm_role"), rs.getString("shop_status"),
                rs.getBoolean("main_owner"), rs.getString("custom_name"), rs.getString("custom_permissions"));
    }

    /**
     * Epoch seconds computed in SQL, so the instant is right whether the column is
     * timestamptz or a UTC timestamp (hibernate.jdbc.time_zone=UTC).
     */
    private static Instant epoch(ResultSet rs, String column) throws SQLException {
        double seconds = rs.getDouble(column);
        return rs.wasNull() ? null : Instant.ofEpochMilli(Math.round(seconds * 1000));
    }

    private static <E extends Enum<E>> E parse(Class<E> type, String value) {
        if (value == null) return null;
        try {
            return Enum.valueOf(type, value);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
