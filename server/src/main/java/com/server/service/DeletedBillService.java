package com.server.service;

import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;
import com.server.dto.activity.ActivityResponse;
import com.server.dto.bill.DeletedBillCopy;
import com.server.dto.bill.DeletedBillList;
import com.server.dto.bill.DeletedBillResponse;
import com.server.exception.ResourceNotFoundException;
import com.server.model.ActivityAction;
import com.server.model.Bill;
import com.server.model.BillItem;
import com.server.service.ActivityChanges.Change;
import com.server.util.Quantities;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Deleted bills (29 Oct 2026), read from the activity log: a deleted bill is gone from
 * {@code bills}, and its {@code BILL_DELETED} entry is what's left of it. That entry keeps a full
 * copy of the bill ({@link #copyOf}, written when {@link BillService#delete} runs). An entry from
 * before kept the bill's fields as text ("Atta × 2 @ Rs 400"), which are read back here as far as
 * they go. Only the selected firm's entries are read, so another firm's deleted bill is not found.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class DeletedBillService {

    public static final int MAX_PAGE_SIZE = 50;
    private static final String BILL = "BILL";
    private static final TypeReference<List<Change>> CHANGES = new TypeReference<>() {};
    /** One line of an older entry's Items: "Atta × 2.5 @ Rs 1,040" (ActivityChanges.bill). */
    private static final Pattern ITEM = Pattern.compile("(.+?) × (\\d+(?:\\.\\d+)?) @ (-?Rs [\\d,]+(?:\\.\\d+)?)(?:, |$)");
    /** The end of a long Items list: " and 4 more". */
    private static final Pattern MORE = Pattern.compile(" and \\d+ more$");
    /** One of an older entry's Payments: "Rs 100 Cash on 29 Oct 2026, 3:15 pm by Imran" (ActivityChanges.payments). */
    private static final Pattern PAYMENT = Pattern.compile(
            "(-?Rs [\\d,]+(?:\\.\\d+)?)(?: ([A-Za-z]+))? on (.+?(?:am|pm|null))(?: by (.+?))?(?=, -?Rs |$)");
    private static final Pattern MONEY = Pattern.compile("(-?)(?:Rs )?(\\d[\\d,]*(?:\\.\\d+)?)");

    private final NamedParameterJdbcTemplate jdbc;
    private final ObjectMapper objectMapper;
    private final ActivityQueryService activityQueryService;

    // ------------------------------------------------------------------ the copy

    /**
     * The bill whole, as it is now, to keep with its {@code BILL_DELETED} entry: each line with its
     * unit and line total, every amount, each payment and return with who took it, and who made,
     * last edited and cancelled it. Called just before the bill is deleted, in the delete's transaction.
     */
    public DeletedBillCopy copyOf(Long shopId, Bill bill) {
        ActivityQueryService.Who edited = activityQueryService
                .latest(shopId, BILL, List.of(bill.getId()), ActivityAction.BILL_EDITED).get(bill.getId());
        ActivityQueryService.Who cancelled = bill.getStatus() == Bill.BillStatus.CANCELLED ? activityQueryService
                .latest(shopId, BILL, List.of(bill.getId()), ActivityAction.BILL_CANCELLED).get(bill.getId()) : null;
        Map<Long, String> units = units(bill.getItems());
        return new DeletedBillCopy(
                bill.getBillNumber(),
                bill.getStatus() != null ? bill.getStatus().name() : null,
                bill.getCustomer() != null ? bill.getCustomer().getName() : null,
                bill.getCustomer() != null ? bill.getCustomer().getPhone() : null,
                bill.getWarehouse() != null ? bill.getWarehouse().getName() : null,
                bill.getCreatedBy() != null ? bill.getCreatedBy().getName() : null,
                iso(bill.getCreatedAt()),
                edited != null ? edited.actorName() : null,
                edited != null ? edited.at() : iso(bill.getEditedAt()),
                cancelled != null ? cancelled.actorName() : null,
                cancelled != null ? cancelled.at() : null,
                bill.getSubtotal(),
                bill.getDiscountAmount(),
                bill.getDiscountType() != null ? bill.getDiscountType().name() : null,
                bill.getTaxAmount(),
                bill.getRoundOff(),
                BillService.chargeLines(bill),
                bill.getTotalAmount(),
                bill.getPaidAmount(),
                bill.getDueAmount(),
                bill.getReturnedAmount(),
                bill.getRefundedAmount(),
                bill.getNotes(),
                bill.getItems().stream().map(i -> new DeletedBillCopy.Item(i.getProductName(), i.getQuantity(),
                        i.getUnit() != null ? i.getUnit() : i.getProduct() != null ? units.get(i.getProduct().getId()) : null,
                        i.getUnitPrice(), i.getTotalPrice(), Quantities.orZero(i.getReturnedQuantity()))).toList(),
                bill.getPayments().stream().map(p -> new DeletedBillCopy.Payment(p.getAmount(),
                        p.getPaymentMode() != null ? p.getPaymentMode().name() : null, iso(p.getPaidAt()),
                        p.getReceivedBy() != null ? p.getReceivedBy().getName() : null, p.getNotes())).toList(),
                bill.getReturns().stream().map(r -> new DeletedBillCopy.Return(r.getReturnNumber(), iso(r.getCreatedAt()),
                        r.getCreatedBy() != null ? r.getCreatedBy().getName() : null, r.getTotalAmount(),
                        r.getDueAdjusted(), r.getRefundAmount(), r.getRefundMode() != null ? r.getRefundMode().name() : null,
                        r.getRestocked(), r.getReason(),
                        r.getItems().stream().map(ri -> new DeletedBillCopy.ReturnItem(ri.getProductName(), ri.getQuantity(),
                                ri.getUnitPrice(), ri.getTotalPrice())).toList())).toList());
    }

    /**
     * The unit of each catalogue product on a line that kept none (made before lines kept their
     * unit), read straight from {@code products}: a product deleted since (soft-deleted, so hidden
     * from the entity) still has its unit, and loading it can't fail.
     */
    private Map<Long, String> units(List<BillItem> items) {
        List<Long> ids = items.stream().filter(i -> i.getUnit() == null && i.getProduct() != null).map(i -> i.getProduct().getId())
                .distinct().toList();
        Map<Long, String> out = new HashMap<>();
        if (ids.isEmpty()) return out;
        jdbc.query("SELECT id, unit FROM products WHERE id IN (:ids)", new MapSqlParameterSource("ids", ids),
                rs -> { out.put(rs.getLong("id"), rs.getString("unit")); });
        return out;
    }

    // ------------------------------------------------------------------ reading

    /** The firm's deleted bills, newest deletion first; {@code q} finds a bill number or customer. */
    @Transactional(readOnly = true)
    public DeletedBillList list(Long shopId, int page, int size, String q) {
        int safeSize = Math.min(Math.max(size, 1), MAX_PAGE_SIZE);
        int safePage = Math.max(page, 0);
        MapSqlParameterSource params = new MapSqlParameterSource()
                .addValue("shopId", shopId).addValue("action", ActivityAction.BILL_DELETED.name()).addValue("type", BILL);
        StringBuilder where = new StringBuilder(" WHERE a.shop_id = :shopId AND a.action = :action AND a.entity_type = :type");
        if (q != null && !q.isBlank()) {
            // The entry's summary is "B-0012 · Ram Traders · Rs 5,000": the number and the customer.
            String text = q.trim();
            if (text.length() > 100) text = text.substring(0, 100);
            where.append(" AND a.details ILIKE :q ESCAPE '\\'");
            params.addValue("q", "%" + text.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%");
        }
        Long total = jdbc.queryForObject("SELECT COUNT(*) FROM audit_log a" + where, params, Long.class);
        params.addValue("limit", safeSize).addValue("offset", (long) safePage * safeSize);
        List<DeletedBillList.Row> rows = jdbc.query("""
                SELECT a.id, a.entity_id, a.performed_at, a.actor_name, a.actor_role, a.details, a.changes
                  FROM audit_log a
                """ + where + " ORDER BY a.performed_at DESC, a.id DESC LIMIT :limit OFFSET :offset",
                params, (rs, i) -> row(rs));
        return new DeletedBillList(rows, total != null ? total : 0, safePage, safeSize);
    }

    /** One deleted bill by its activity entry's id, with its history; another firm's (or anything else) is not found. */
    @Transactional(readOnly = true)
    public DeletedBillResponse get(Long shopId, Long id) {
        MapSqlParameterSource params = new MapSqlParameterSource()
                .addValue("id", id).addValue("shopId", shopId)
                .addValue("action", ActivityAction.BILL_DELETED.name()).addValue("type", BILL);
        List<Entry> found = jdbc.query("""
                SELECT a.id, a.entity_id, a.performed_at, a.actor_name, a.actor_role, a.details, a.changes, a.snapshot
                  FROM audit_log a
                 WHERE a.id = :id AND a.shop_id = :shopId AND a.action = :action AND a.entity_type = :type
                """, params, (rs, i) -> new Entry(rs.getLong("id"), longOrNull(rs, "entity_id"),
                instant(rs.getTimestamp("performed_at")), rs.getString("actor_name"), rs.getString("actor_role"),
                rs.getString("details"), fields(rs.getString("changes")), rs.getString("snapshot")));
        if (found.isEmpty()) throw new ResourceNotFoundException("Deleted bill not found");
        Entry e = found.get(0);
        List<ActivityResponse> history = e.billId() != null ? activityQueryService.history(shopId, BILL, e.billId()) : List.of();
        DeletedBillCopy copy = read(e.snapshot());
        boolean full = copy != null;
        if (!full) copy = fromFields(e.fields(), e.details(), history);
        return new DeletedBillResponse(e.id(), e.billId(), e.actorName(), e.actorRole(), e.at(),
                e.fields().get("Reason"), full, copy, history);
    }

    private record Entry(Long id, Long billId, String at, String actorName, String actorRole, String details,
                         Map<String, String> fields, String snapshot) {}

    private DeletedBillList.Row row(ResultSet rs) throws SQLException {
        Map<String, String> was = fields(rs.getString("changes"));
        String[] line = parts(rs.getString("details"));
        return new DeletedBillList.Row(rs.getLong("id"), longOrNull(rs, "entity_id"),
                or(was.get("Bill"), part(line, 0)), or(was.get("Customer"), part(line, 1)),
                money(or(was.get("Total"), part(line, 2))),
                was.get("Made by"), iso(ActivityChanges.parseWhen(was.get("Made on"))),
                rs.getString("actor_name"), rs.getString("actor_role"), instant(rs.getTimestamp("performed_at")));
    }

    private DeletedBillCopy read(String snapshot) {
        if (snapshot == null || snapshot.isBlank()) return null;
        try {
            return objectMapper.readValue(snapshot, DeletedBillCopy.class);
        } catch (Exception ex) {
            // Show what the entry's fields kept rather than nothing.
            log.warn("A deleted bill's copy couldn't be read: {}", ex.getMessage());
            return null;
        }
    }

    // ------------------------------------------------------------------ an entry from before 29 Oct 2026

    /**
     * The bill from an older entry's fields ("Bill", "Customer", "Items", "Total", "Payments",
     * "Made by", …; the oldest have only the summary), and who last edited or cancelled it from its
     * history. What the entry never kept (units, line totals as billed, subtotal, returns) is null.
     */
    private static DeletedBillCopy fromFields(Map<String, String> was, String details, List<ActivityResponse> history) {
        String[] line = parts(details);
        ActivityResponse edited = last(history, ActivityAction.BILL_EDITED);
        ActivityResponse cancelled = last(history, ActivityAction.BILL_CANCELLED);
        String status = was.get("Status");
        return new DeletedBillCopy(
                or(was.get("Bill"), part(line, 0)),
                status != null ? status.toUpperCase(Locale.ROOT) : null,
                or(was.get("Customer"), part(line, 1)),
                null,
                was.get("Godown"),
                was.get("Made by"),
                iso(ActivityChanges.parseWhen(was.get("Made on"))),
                edited != null ? edited.getActorName() : null,
                edited != null ? edited.getAt() : null,
                cancelled != null ? cancelled.getActorName() : null,
                cancelled != null ? cancelled.getAt() : null,
                null,
                // Older entries wrote a percent discount's amount with a % sign: the number is rupees.
                money(was.get("Discount")),
                null,
                null,
                null,
                null,
                money(or(was.get("Total"), part(line, 2))),
                money(was.get("Paid")),
                money(was.get("Due")),
                money(was.get("Returned")),
                null,
                was.get("Notes"),
                items(was.get("Items")),
                payments(was.get("Payments")),
                List.of());
    }

    private static List<DeletedBillCopy.Item> items(String text) {
        List<DeletedBillCopy.Item> out = new ArrayList<>();
        if (text == null) return out;
        Matcher m = ITEM.matcher(MORE.matcher(text).replaceFirst(""));
        while (m.find()) {
            BigDecimal qty = new BigDecimal(m.group(2));
            BigDecimal price = money(m.group(3));
            out.add(new DeletedBillCopy.Item(m.group(1), qty, null, price,
                    price != null ? Quantities.lineTotal(price, qty) : null, null));
        }
        return out;
    }

    private static List<DeletedBillCopy.Payment> payments(String text) {
        List<DeletedBillCopy.Payment> out = new ArrayList<>();
        if (text == null) return out;
        Matcher m = PAYMENT.matcher(text);
        while (m.find()) {
            out.add(new DeletedBillCopy.Payment(money(m.group(1)),
                    m.group(2) != null ? m.group(2).toUpperCase(Locale.ROOT) : null,
                    iso(ActivityChanges.parseWhen(m.group(3))), m.group(4), null));
        }
        return out;
    }

    private static ActivityResponse last(List<ActivityResponse> history, ActivityAction action) {
        ActivityResponse found = null;
        for (ActivityResponse h : history) if (action.name().equals(h.getAction())) found = h;
        return found;
    }

    // ------------------------------------------------------------------ helpers

    /** An entry's changes as field → value before (a delete's "from"), in order. */
    private Map<String, String> fields(String json) {
        Map<String, String> out = new LinkedHashMap<>();
        if (json == null || json.isBlank()) return out;
        try {
            for (Change c : objectMapper.readValue(json, CHANGES)) {
                if (c.field() != null && c.from() != null) out.putIfAbsent(c.field(), c.from());
            }
        } catch (Exception ex) {
            // An unreadable entry still lists, from its summary.
        }
        return out;
    }

    /** "Rs 1,25,000.50" → 125000.50 (also "-Rs 5", and "50%"); null when there's no number. */
    static BigDecimal money(String text) {
        if (text == null) return null;
        Matcher m = MONEY.matcher(text);
        if (!m.find()) return null;
        BigDecimal v = new BigDecimal(m.group(2).replace(",", ""));
        return m.group(1).isEmpty() ? v : v.negate();
    }

    private static String[] parts(String details) {
        return details != null ? details.split(" · ") : new String[0];
    }

    private static String part(String[] parts, int i) {
        return i < parts.length && !parts[i].isBlank() ? parts[i].trim() : null;
    }

    private static String or(String a, String b) {
        return a != null ? a : b;
    }

    private static Long longOrNull(ResultSet rs, String column) throws SQLException {
        Object v = rs.getObject(column);
        return v != null ? ((Number) v).longValue() : null;
    }

    private static String iso(Instant at) {
        return at != null ? at.toString() : null;
    }

    private static String instant(Timestamp ts) {
        return ts != null ? ts.toInstant().toString() : null;
    }
}
