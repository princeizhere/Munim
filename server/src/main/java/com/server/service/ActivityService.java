package com.server.service;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;
import com.server.model.*;
import com.server.repository.AuditLogRepository;
import com.server.repository.UserRepository;
import com.server.security.AccessCache;
import com.server.security.UserPrincipal;
import com.server.service.ActivityChanges.Change;
import com.server.util.MultiRowInsert;
import jakarta.persistence.EntityManager;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Types;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Writes the activity log: who did what, in which firm, when, and what changed.
 * <p>
 * Every create, edit, cancel and delete calls {@link #record} inside its own transaction,
 * so the entry is saved with the change and disappears with it if the change rolls back.
 * The person is the one signed in for the request; their name and role in the firm are
 * copied into the entry so it still reads right after they're renamed or removed.
 * Someone who isn't signed in (a sign-in attempt, an online catalogue order) is passed
 * explicitly as an {@link Actor}.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ActivityService {

    public static final String ADMIN_ROLE = "ADMIN";
    public static final String CUSTOMER_ROLE = "CUSTOMER";
    private static final String COLUMNS = "user_id, shop_id, actor_name, actor_role, area, action, entity_type, entity_id,"
            + " details, changes, performed_at";

    private final AuditLogRepository repository;
    private final UserRepository userRepository;
    private final AccessCache accessCache;
    private final EntityManager entityManager;
    private final ObjectMapper objectMapper;
    private final JdbcTemplate jdbc;

    /** Who did it, as the entry will show them. {@code userId} is null for someone who isn't signed in. */
    public record Actor(Long userId, String name, String role) {
        /** A customer ordering from the online catalogue. */
        public static Actor customer(String name, String phone) {
            return new Actor(null, "Online catalogue: " + name + (phone != null ? " (" + phone + ")" : ""), CUSTOMER_ROLE);
        }
    }

    /** One of many records logged at once (an import's): its id and the line naming it. */
    public record Entry(Long entityId, String summary) {}

    /** An entry saved together with the save's others ({@link #recordAll}): who, in which firm, and what. */
    public record Pending(Actor actor, Long shopId, ActivityAction action, String entityType, Long entityId,
                          String summary, List<Change> changes) {}

    /** Something the signed-in person did in firm {@code shopId}. */
    public void record(Long shopId, ActivityAction action, String entityType, Long entityId, String summary) {
        record(shopId, action, entityType, entityId, summary, List.of());
    }

    public void record(Long shopId, ActivityAction action, String entityType, Long entityId, String summary,
                       List<Change> changes) {
        save(currentActor(shopId), shopId, action, entityType, entityId, summary, changes, null);
    }

    /** As {@link #record}, with a full copy of what was deleted, kept as JSON: a deleted bill's ({@code DeletedBillCopy}). */
    public void record(Long shopId, ActivityAction action, String entityType, Long entityId, String summary,
                       List<Change> changes, Object snapshot) {
        save(currentActor(shopId), shopId, action, entityType, entityId, summary, changes, snapshot);
    }

    /** As {@link #record}, by someone named explicitly. */
    public void recordAs(Actor actor, Long shopId, ActivityAction action, String entityType, Long entityId,
                         String summary, List<Change> changes) {
        save(actor, shopId, action, entityType, entityId, summary, changes, null);
    }

    /**
     * One entry for each of {@code entries}, all the same {@code action} by {@code actor} with the
     * same short {@code changes}: an import's records, each logged as added by whoever imported
     * them. The caller works out {@code actor} once ({@link #currentActor}), and the entries go in
     * one statement (a few for a very long list), in the caller's transaction, so they're saved and
     * rolled back with the records.
     */
    public void recordEach(Actor actor, Long shopId, ActivityAction action, String entityType, List<Entry> entries,
                           List<Change> changes) {
        recordAll(entries.stream()
                .map(e -> new Pending(actor, shopId, action, entityType, e.entityId(), e.summary(), changes)).toList());
    }

    /** As {@link #record}, saved later together with the save's other entries ({@link #recordAll}). */
    public Pending entry(Long shopId, ActivityAction action, String entityType, Long entityId, String summary,
                         List<Change> changes) {
        return new Pending(currentActor(shopId), shopId, action, entityType, entityId, summary, changes);
    }

    /**
     * Several entries of one save (one per firm a person works in, one per bill delivered, ...) in
     * one statement, where saving each takes a round trip of its own; in the caller's transaction,
     * so they're saved and rolled back with the change. Entries with the same changes share their
     * JSON. A statement takes at most 32,767 values, so a very long list goes in a few.
     */
    public void recordAll(List<Pending> entries) {
        if (entries.isEmpty()) return;
        OffsetDateTime at = Instant.now().atOffset(ZoneOffset.UTC);
        Map<List<Change>, String> jsonOf = new IdentityHashMap<>();
        MultiRowInsert.insert(jdbc, "audit_log", COLUMNS, entries, (ps, i, e) -> {
            Actor actor = e.actor();
            if (actor.userId() != null) ps.setLong(i++, actor.userId()); else ps.setNull(i++, Types.BIGINT);
            if (e.shopId() != null) ps.setLong(i++, e.shopId()); else ps.setNull(i++, Types.BIGINT);
            ps.setString(i++, ActivityChanges.cut(actor.name()));
            ps.setString(i++, actor.role());
            ps.setString(i++, e.action().area().name());
            ps.setString(i++, e.action().name());
            ps.setString(i++, e.entityType());
            if (e.entityId() != null) ps.setLong(i++, e.entityId()); else ps.setNull(i++, Types.BIGINT);
            ps.setString(i++, ActivityChanges.cut(e.summary()));
            ps.setString(i++, e.changes() == null ? null : jsonOf.computeIfAbsent(e.changes(), this::json));
            ps.setObject(i++, at);
            return i;
        });
    }

    /**
     * Something about a person's own account (signing in, their password or profile): one
     * entry in each firm they own or work in, so each owner sees it on their Activity page
     * (all in one statement). A person with no firm (the Munim team) gets one entry with no firm.
     */
    public void recordForPerson(Long userId, ActivityAction action, String summary, List<Change> changes) {
        AccessCache.UserAccess access = accessCache.get(userId);
        if (access == null) return;
        String name = userRepository.findNameById(userId).orElse("Someone");
        Set<Long> seen = new HashSet<>();
        List<Pending> entries = new ArrayList<>();
        for (AccessCache.FirmAccess firm : access.firms()) {
            if (firm.shopId() == null || !seen.add(firm.shopId())) continue;
            String role = firm.actorRole();
            entries.add(new Pending(new Actor(userId, name, role), firm.shopId(), action, "USER", userId, summary, changes));
        }
        if (seen.isEmpty()) {
            entries.add(new Pending(new Actor(userId, name, access.isSuperAdmin() ? ADMIN_ROLE : null), null, action,
                    "USER", userId, summary, changes));
        }
        recordAll(entries);
    }

    /**
     * As {@link #recordForPerson}, saved on its own: for something that's refused right
     * after (a wrong password), which saves nothing else or whose own transaction rolls back.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void recordForPersonApart(Long userId, ActivityAction action, String summary) {
        recordForPerson(userId, action, summary, List.of());
    }

    /**
     * Something the signed-in owner did to one of their people (added, changed, removed): one
     * entry in each firm the person works in, so each firm's log shows it.
     */
    public void recordAboutPerson(Long personId, ActivityAction action, String summary, List<Change> changes) {
        recordInFirms(memberFirms(personId), action, personId, summary, changes);
    }

    /** As {@link #recordAboutPerson}, in the given firms (the person's firms before a change); one statement for all. */
    public void recordInFirms(java.util.Collection<Long> shopIds, ActivityAction action, Long personId, String summary,
                              List<Change> changes) {
        recordAll(new java.util.LinkedHashSet<>(shopIds).stream()
                .map(shopId -> entry(shopId, action, "USER", personId, summary, changes)).toList());
    }

    /** The firms someone works in as a member (not as the owner who made them; another owner is a member). */
    public List<Long> memberFirms(Long personId) {
        AccessCache.UserAccess access = accessCache.get(personId);
        if (access == null) return List.of();
        return access.firms().stream().filter(f -> !f.isMainOwner()).map(AccessCache.FirmAccess::shopId).distinct().toList();
    }

    /** The signed-in person, with their role in {@code shopId} (ADMIN for the Munim team). */
    public Actor currentActor(Long shopId) {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null || !(auth.getPrincipal() instanceof UserPrincipal principal)) {
            return new Actor(null, "System", null);
        }
        Long userId = principal.getUserId();
        // The name from the cached access (a rename announces itself, see AuthService#updateProfile).
        AccessCache.UserAccess access = accessCache.get(userId);
        String name = access != null && access.name() != null ? access.name() : "Someone";
        String role = null;
        if (principal.getShopId() != null && principal.getShopId().equals(shopId)
                && !User.Role.CUSTOM.name().equals(principal.getRole())) {
            role = principal.getRole();
        } else if (access != null && access.isSuperAdmin()) {
            role = ADMIN_ROLE;
        } else if (access != null && shopId != null) {
            // An own role is kept by its name ("Delivery Boy"), so the log reads right after it's renamed.
            role = access.firm(shopId).map(AccessCache.FirmAccess::actorRole).orElse(null);
        }
        return new Actor(userId, name, role);
    }

    private void save(Actor actor, Long shopId, ActivityAction action, String entityType, Long entityId,
                      String summary, List<Change> changes, Object snapshot) {
        repository.save(AuditLog.builder()
                .user(actor.userId() != null ? entityManager.getReference(User.class, actor.userId()) : null)
                .shop(shopId != null ? entityManager.getReference(Shop.class, shopId) : null)
                .actorName(ActivityChanges.cut(actor.name()))
                .actorRole(actor.role())
                .area(action.area().name())
                .action(action.name())
                .entityType(entityType)
                .entityId(entityId)
                .details(ActivityChanges.cut(summary))
                .changes(json(changes))
                .snapshot(snapshot != null ? json(snapshot) : null)
                .build());
    }

    private String json(List<Change> changes) {
        if (changes == null || changes.isEmpty()) return null;
        return json((Object) changes);
    }

    private String json(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JacksonException e) {
            // Never lose the entry over its details.
            log.warn("Activity changes couldn't be written: {}", e.getMessage());
            return null;
        }
    }
}
