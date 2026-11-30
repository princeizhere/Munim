package com.server.service;

import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;
import com.server.dto.activity.ActivityResponse;
import com.server.dto.activity.RecordHistory;
import com.server.model.ActivityAction;
import com.server.model.ActivityArea;
import com.server.service.ActivityChanges.Change;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Reads the activity log: who did what on one record (a bill's history, shown on the bill
 * itself; a product's, customer's, supplier's or staff member's, shown on theirs), and who last
 * made a given change to each record in a list (one query for a page of bills). The admin
 * console's Activity page is gone (owner, 21 Nov 2026).
 */
@Service
@RequiredArgsConstructor
public class ActivityQueryService {

    private static final TypeReference<List<Change>> CHANGES = new TypeReference<>() {};

    private final NamedParameterJdbcTemplate jdbc;
    private final ObjectMapper objectMapper;

    /** Who did something and when. */
    public record Who(String actorName, String at) {}

    /**
     * Everything done to one record, oldest first: what the bill page shows as its history. A busy
     * record shows its newest 200 entries.
     */
    @Transactional(readOnly = true)
    public List<ActivityResponse> history(Long shopId, String entityType, Long entityId) {
        MapSqlParameterSource params = new MapSqlParameterSource()
                .addValue("shopId", shopId).addValue("type", entityType).addValue("id", entityId);
        return jdbc.query("""
                SELECT * FROM (
                    SELECT a.id, a.performed_at, a.user_id, a.actor_name, a.actor_role, a.area, a.action,
                           a.entity_type, a.entity_id, a.details, a.changes, a.shop_id, NULL AS shop_name
                      FROM audit_log a
                     WHERE a.shop_id = :shopId AND a.entity_type = :type AND a.entity_id = :id
                     ORDER BY a.performed_at DESC, a.id DESC
                     LIMIT 200) h
                 ORDER BY h.performed_at, h.id
                """, params, rowMapper(false));
    }

    /**
     * For each record in {@code ids}, who did {@code action} to it last, and when: one query for a
     * whole page of bills ("Cancelled by Amol", "Edited by Lakshya").
     */
    @Transactional(readOnly = true)
    public Map<Long, Who> latest(Long shopId, String entityType, Collection<Long> ids, ActivityAction action) {
        return who(List.of(shopId), entityType, ids, List.of(action));
    }

    /**
     * One product, customer or supplier as its page shows it: who added it ({@code added}), who
     * changed it last (one of {@code changes}), and all of those steps, oldest first. Anything else
     * logged against it (a payment, a stock move) is shown where that's kept. A record an import
     * added has its own "added" entry, saying where it came from. {@code createdAt} is the record's
     * own date, for one the log has no "added" entry for (older than the log, or imported before
     * 27 Oct 2026).
     */
    @Transactional(readOnly = true)
    public RecordHistory forRecord(Long shopId, String entityType, Long entityId, Instant createdAt,
                                   ActivityAction added, Collection<ActivityAction> changes) {
        return record(List.of(shopId), entityType, entityId, createdAt, added, changes, false);
    }

    /**
     * As {@link #forRecord}, from the firms in {@code shopIds} only: a staff member's history, from
     * their owner's firms. Each entry names its firm; a step logged in each firm at once (switched
     * off, a new password) shows once, naming them all.
     */
    @Transactional(readOnly = true)
    public RecordHistory forRecordInFirms(Collection<Long> shopIds, String entityType, Long entityId, Instant createdAt,
                                          ActivityAction added, Collection<ActivityAction> changes) {
        return record(shopIds, entityType, entityId, createdAt, added, changes, true);
    }

    // ------------------------------------------------------------------ helpers

    private RecordHistory record(Collection<Long> shopIds, String entityType, Long entityId, Instant createdAt,
                                 ActivityAction added, Collection<ActivityAction> changes, boolean acrossFirms) {
        String since = createdAt != null ? createdAt.toString() : null;
        if (shopIds.isEmpty()) return new RecordHistory(null, since, null, null, null, List.of());
        List<String> actions = new ArrayList<>();
        actions.add(added.name());
        changes.forEach(c -> actions.add(c.name()));
        MapSqlParameterSource params = new MapSqlParameterSource()
                .addValue("shopIds", shopIds).addValue("type", entityType).addValue("id", entityId)
                .addValue("actions", actions);
        // The newest 200, shown oldest first.
        List<ActivityResponse> rows = jdbc.query("""
                SELECT * FROM (
                    SELECT a.id, a.performed_at, a.user_id, a.actor_name, a.actor_role, a.area, a.action,
                           a.entity_type, a.entity_id, a.details, a.changes, a.shop_id, s.name AS shop_name
                      FROM audit_log a LEFT JOIN shops s ON s.id = a.shop_id
                     WHERE a.shop_id IN (:shopIds) AND a.entity_type = :type AND a.entity_id = :id
                       AND a.action IN (:actions)
                     ORDER BY a.performed_at DESC, a.id DESC
                     LIMIT 200) h
                 ORDER BY h.performed_at, h.id
                """, params, rowMapper(acrossFirms));
        Added first = added(params, added);
        Who last = who(shopIds, entityType, List.of(entityId), changes).get(entityId);
        return new RecordHistory(
                first != null ? first.actorName() : null,
                first != null ? first.at() : since,
                first != null ? first.from() : null,
                last != null ? last.actorName() : null,
                last != null ? last.at() : null,
                acrossFirms ? sameStepOnce(rows) : rows);
    }

    /** Who added a record, when, and where from (an import's "a Tally XML import", else null). */
    private record Added(String actorName, String at, String from) {}

    /** The record's first {@code action} entry (its "added"), or null if the log has none. */
    private Added added(MapSqlParameterSource record, ActivityAction action) {
        MapSqlParameterSource params = new MapSqlParameterSource(record.getValues()).addValue("action", action.name());
        List<Added> found = jdbc.query("""
                SELECT a.actor_name, a.performed_at, a.changes
                  FROM audit_log a
                 WHERE a.shop_id IN (:shopIds) AND a.entity_type = :type AND a.entity_id = :id AND a.action = :action
                 ORDER BY a.performed_at, a.id
                 LIMIT 1
                """, params, (rs, i) -> new Added(rs.getString("actor_name"), instant(rs.getTimestamp("performed_at")),
                changes(rs.getString("changes")).stream()
                        .filter(c -> ActivityChanges.FROM.equals(c.field()) && c.from() == null)
                        .map(Change::to).findFirst().orElse(null)));
        return found.isEmpty() ? null : found.get(0);
    }

    /** For each record in {@code ids}, who did one of {@code actions} to it last, and when: one query. */
    private Map<Long, Who> who(Collection<Long> shopIds, String entityType, Collection<Long> ids,
                               Collection<ActivityAction> actions) {
        if (ids.isEmpty() || actions.isEmpty()) return Map.of();
        MapSqlParameterSource params = new MapSqlParameterSource()
                .addValue("shopIds", shopIds).addValue("type", entityType).addValue("ids", ids)
                .addValue("actions", actions.stream().map(Enum::name).toList());
        Map<Long, Who> out = new HashMap<>();
        jdbc.query("""
                SELECT DISTINCT ON (a.entity_id) a.entity_id, a.actor_name, a.performed_at
                  FROM audit_log a
                 WHERE a.shop_id IN (:shopIds) AND a.entity_type = :type AND a.entity_id IN (:ids)
                   AND a.action IN (:actions)
                 ORDER BY a.entity_id, a.performed_at DESC, a.id DESC
                """, params, rs -> {
            out.put(rs.getLong("entity_id"), new Who(rs.getString("actor_name"), instant(rs.getTimestamp("performed_at"))));
        });
        return out;
    }

    /**
     * A step logged in several firms at once (a staff member switched off is in each of their
     * firms' logs) as one entry naming every firm: the same action, person, summary and changes,
     * a few seconds apart at most, in another firm.
     */
    private static List<ActivityResponse> sameStepOnce(List<ActivityResponse> rows) {
        List<ActivityResponse> out = new ArrayList<>();
        List<Set<Long>> firms = new ArrayList<>();
        for (ActivityResponse r : rows) {
            int last = out.size() - 1;
            if (last >= 0 && !firms.get(last).contains(r.getShopId()) && sameStep(out.get(last), r)) {
                ActivityResponse step = out.get(last);
                firms.get(last).add(r.getShopId());
                step.setShopName(step.getShopName() + ", " + r.getShopName());
                // Someone changing their own profile has a role in each firm: show none if they differ.
                if (!Objects.equals(step.getActorRole(), r.getActorRole())) step.setActorRole(null);
                continue;
            }
            out.add(r);
            firms.add(new HashSet<>(List.of(r.getShopId())));
        }
        return out;
    }

    private static boolean sameStep(ActivityResponse a, ActivityResponse b) {
        return Objects.equals(a.getAction(), b.getAction()) && Objects.equals(a.getUserId(), b.getUserId())
                && Objects.equals(a.getActorName(), b.getActorName()) && Objects.equals(a.getSummary(), b.getSummary())
                && Objects.equals(a.getChanges(), b.getChanges())
                && Duration.between(Instant.parse(a.getAt()), Instant.parse(b.getAt())).abs().getSeconds() < 5;
    }

    private RowMapper<ActivityResponse> rowMapper(boolean withFirm) {
        return (rs, i) -> {
            String area = rs.getString("area");
            ActivityArea a = area != null ? ActivityArea.valueOf(area) : null;
            return ActivityResponse.builder()
                    .id(rs.getLong("id"))
                    .at(instant(rs.getTimestamp("performed_at")))
                    .userId(rs.getObject("user_id") != null ? rs.getLong("user_id") : null)
                    .actorName(rs.getString("actor_name"))
                    .actorRole(rs.getString("actor_role"))
                    .area(area)
                    .areaLabel(a != null ? a.label() : null)
                    .action(rs.getString("action"))
                    .label(label(rs.getString("action")))
                    .entityType(rs.getString("entity_type"))
                    .entityId(rs.getObject("entity_id") != null ? rs.getLong("entity_id") : null)
                    .summary(rs.getString("details"))
                    .changes(changes(rs.getString("changes")))
                    .shopId(withFirm && rs.getObject("shop_id") != null ? rs.getLong("shop_id") : null)
                    .shopName(withFirm ? rs.getString("shop_name") : null)
                    .build();
        };
    }

    private List<Change> changes(String json) {
        if (json == null || json.isBlank()) return List.of();
        try {
            return objectMapper.readValue(json, CHANGES);
        } catch (Exception e) {
            return new ArrayList<>();
        }
    }

    private static String label(String action) {
        ActivityAction known = ActivityAction.parse(action);
        return known != null ? known.label() : ActivityChanges.label(action).toLowerCase(Locale.ROOT);
    }

    private static String instant(Timestamp ts) {
        return ts != null ? ts.toInstant().toString() : null;
    }
}
