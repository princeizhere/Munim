package com.server.service;

import com.server.dto.activity.RecordHistory;
import com.server.dto.supplier.SupplierPaymentRequest;
import com.server.dto.supplier.SupplierPaymentResponse;
import com.server.dto.supplier.SupplierRequest;
import com.server.dto.supplier.SupplierResponse;
import com.server.dto.supplier.SupplierSummary;
import com.server.exception.BadRequestException;
import com.server.exception.ConflictException;
import com.server.exception.ResourceNotFoundException;
import com.server.model.*;
import com.server.repository.*;
import com.server.util.Hinglish;
import com.server.util.MultiRowInsert;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

@Service
@RequiredArgsConstructor
public class SupplierService {

    private final SupplierRepository supplierRepository;
    private final SupplierPaymentRepository supplierPaymentRepository;
    private final ShopRepository shopRepository;
    private final UserRepository userRepository;
    private final PurchaseRepository purchaseRepository;
    private final AdvisoryLocks advisoryLocks;
    private final ActivityService activity;
    private final ActivityQueryService activityQueryService;
    private final JdbcTemplate jdbc;
    private final NamedParameterJdbcTemplate named;
    private final FirmColumnsService firmColumns;

    @jakarta.persistence.PersistenceContext
    private jakarta.persistence.EntityManager entityManager;

    /** A supplier as the lists show them, with their last payment (lp): read by {@link #row}. */
    private static final String ROW = "s.id, s.name, s.phone, s.gstin, s.company, s.extra, s.shop_id,"
            + " COALESCE(s.total_due, 0) AS total_due, lp.paid_at, lp.amount";

    /** The most companies the Suppliers list can be kept to at once. */
    static final int MAX_COMPANIES = 100;

    /**
     * Whether supplier {@code s} sells a product whose company (pr.company) meets {@code test}: one
     * bought from them (a purchase not cancelled) or linked to them on Products.
     */
    private static String sellsCompany(String test) {
        return "(EXISTS (SELECT 1 FROM purchases pu JOIN purchase_items pi ON pi.purchase_id = pu.id"
                + " JOIN products pr ON pr.id = pi.product_id WHERE pu.shop_id = s.shop_id AND pu.supplier_id = s.id"
                + " AND pu.status <> 'CANCELLED' AND " + test + ")"
                + " OR EXISTS (SELECT 1 FROM product_suppliers ps JOIN products pr ON pr.id = ps.product_id"
                + " WHERE ps.supplier_id = s.id AND " + test + "))";
    }

    public Page<SupplierResponse> list(Long shopId, String q, Pageable pageable) {
        return list(shopId, q, null, pageable);
    }

    /**
     * One page of the firm's suppliers, A to Z, with each one's last payment and companies: the
     * Suppliers page and every supplier picker read this, never the whole list. {@code q} (spaces
     * tidied, any capitals) finds a name, company (typed, or of what was bought from them), GSTIN or
     * phone; Hindi typed in Devanagari also finds the name in English letters (Hinglish#toRoman), and
     * 3 or more digits the phone. {@code companies}: only suppliers of any of them (any capitals). The
     * page and its count in one statement (ix_suppliers_shop_name gives the order); the count apart only
     * for a page past the end.
     */
    @Transactional(readOnly = true)
    public Page<SupplierResponse> list(Long shopId, String q, List<String> companies, Pageable pageable) {
        MapSqlParameterSource params = new MapSqlParameterSource().addValue("shopId", shopId)
                .addValue("limit", pageable.getPageSize()).addValue("offset", pageable.getOffset());
        StringBuilder where = new StringBuilder("s.shop_id = :shopId");
        Set<String> wanted = new java.util.LinkedHashSet<>();
        if (companies != null) {
            for (String c : companies) {
                String key = c == null ? "" : c.trim().toLowerCase(Locale.ROOT);
                if (!key.isEmpty()) wanted.add(key);
            }
        }
        if (wanted.size() > MAX_COMPANIES) throw new BadRequestException("Pick at most " + MAX_COMPANIES + " companies at a time");
        if (!wanted.isEmpty()) {
            params.addValue("companies", wanted);
            where.append(" AND (lower(btrim(s.company)) IN (:companies) OR ")
                    .append(sellsCompany("lower(btrim(pr.company)) IN (:companies)")).append(')');
        }
        String text = q == null ? "" : q.trim().replaceAll("\\s+", " ").toLowerCase(Locale.ROOT);
        if (!text.isEmpty()) {
            params.addValue("text", contains(text));
            where.append(" AND (lower(s.name) LIKE :text OR lower(s.company) LIKE :text OR lower(s.gstin) LIKE :text"
                    + " OR s.phone LIKE :text"
                    // The companies of what was bought from them (22 Nov 2026).
                    + " OR " + sellsCompany("lower(pr.company) LIKE :text")
                    // The firm's own columns' values (16 Nov 2026).
                    + " OR (s.extra IS NOT NULL AND EXISTS (SELECT 1 FROM jsonb_each_text(s.extra::jsonb) e WHERE lower(e.value) LIKE :text))");
            String roman = Hinglish.toRoman(text).toLowerCase(Locale.ROOT);
            if (!roman.equals(text)) {
                params.addValue("roman", contains(roman));
                where.append(" OR lower(s.name) LIKE :roman");
            }
            String digits = text.replaceAll("\\D", "");
            if (digits.length() >= 3) {
                params.addValue("digits", contains(digits));
                where.append(" OR s.phone LIKE :digits");
            }
            where.append(')');
        }
        List<SupplierResponse> rows = new ArrayList<>();
        long[] total = {0};
        named.query("SELECT " + ROW + ", (SELECT COUNT(*) FROM suppliers s WHERE " + where + ") AS total"
                + " FROM (SELECT s.id FROM suppliers s WHERE " + where
                + " ORDER BY lower(s.name), s.id LIMIT :limit OFFSET :offset) p JOIN suppliers s ON s.id = p.id"
                + " LEFT JOIN LATERAL (SELECT paid_at, amount FROM supplier_payments WHERE supplier_id = s.id"
                + " ORDER BY paid_at DESC, id DESC LIMIT 1) lp ON true ORDER BY lower(s.name), s.id", params, rs -> {
                    rows.add(row(rs));
                    total[0] = rs.getLong("total");
                });
        if (rows.isEmpty() && pageable.getOffset() > 0) {
            Long count = named.queryForObject("SELECT COUNT(*) FROM suppliers s WHERE " + where, params, Long.class);
            total[0] = count != null ? count : 0;
        }
        Map<Long, List<String>> sold = companiesOf(shopId, rows.stream().map(SupplierResponse::getId).toList());
        for (SupplierResponse r : rows) r.setCompanies(withTyped(sold.get(r.getId()), r.getCompany()));
        return new PageImpl<>(rows, pageable, total[0]);
    }

    /**
     * Each of these suppliers' companies, in one statement: the companies (trimmed, capitals-only
     * differences as one, spelt as most of the products spell it) of the products bought from them
     * (purchases not cancelled) and of the products linked to them, the most bought first (by purchase
     * value; linked only: after them), then by name. A supplier with none is left out.
     */
    private Map<Long, List<String>> companiesOf(Long shopId, java.util.Collection<Long> supplierIds) {
        Map<Long, List<String>> out = new java.util.HashMap<>();
        if (supplierIds.isEmpty()) return out;
        named.query("SELECT x.supplier_id, mode() WITHIN GROUP (ORDER BY btrim(pr.company)) AS name"
                + " FROM (SELECT pu.supplier_id, pi.product_id, pi.total_price AS amount FROM purchases pu"
                + "        JOIN purchase_items pi ON pi.purchase_id = pu.id"
                + "       WHERE pu.shop_id = :shopId AND pu.supplier_id IN (:ids) AND pu.status <> 'CANCELLED'"
                + "       UNION ALL"
                + "      SELECT ps.supplier_id, ps.product_id, 0 FROM product_suppliers ps WHERE ps.supplier_id IN (:ids)) x"
                + " JOIN products pr ON pr.id = x.product_id"
                + " WHERE pr.shop_id = :shopId AND btrim(COALESCE(pr.company, '')) <> ''"
                + " GROUP BY x.supplier_id, lower(btrim(pr.company))"
                + " ORDER BY x.supplier_id, SUM(x.amount) DESC, lower(btrim(pr.company))",
                new MapSqlParameterSource("shopId", shopId).addValue("ids", supplierIds),
                rs -> { out.computeIfAbsent(rs.getLong(1), k -> new ArrayList<>()).add(rs.getString(2)); });
        return out;
    }

    /** A supplier's companies as shown: those bought from them, then the typed company when it isn't one of them. */
    private static List<String> withTyped(List<String> sold, String typed) {
        List<String> out = sold == null ? new ArrayList<>() : new ArrayList<>(sold);
        String t = typed == null ? "" : typed.trim();
        if (!t.isEmpty() && out.stream().noneMatch(c -> c.equalsIgnoreCase(t))) out.add(t);
        return out;
    }

    /**
     * Every company the firm's suppliers have, for the Suppliers page's Company filter: of what was
     * bought from a supplier or is linked to one, and the typed ones; each once (any capitals, spelt
     * as most spell it), by name.
     */
    @Transactional(readOnly = true)
    public List<String> companies(Long shopId) {
        Map<String, Map<String, Integer>> spellings = new java.util.HashMap<>();
        named.query("SELECT btrim(pr.company) FROM products pr WHERE pr.shop_id = :shopId AND btrim(COALESCE(pr.company, '')) <> ''"
                + " AND (EXISTS (SELECT 1 FROM purchase_items pi JOIN purchases pu ON pu.id = pi.purchase_id"
                + "              WHERE pi.product_id = pr.id AND pu.status <> 'CANCELLED')"
                + "      OR EXISTS (SELECT 1 FROM product_suppliers ps WHERE ps.product_id = pr.id))"
                + " UNION ALL SELECT btrim(s.company) FROM suppliers s WHERE s.shop_id = :shopId AND btrim(COALESCE(s.company, '')) <> ''",
                new MapSqlParameterSource("shopId", shopId), rs -> {
                    String name = rs.getString(1);
                    spellings.computeIfAbsent(name.toLowerCase(Locale.ROOT), k -> new java.util.HashMap<>()).merge(name, 1, Integer::sum);
                });
        List<String> out = new ArrayList<>();
        for (Map<String, Integer> forms : spellings.values()) {
            out.add(forms.entrySet().stream()
                    .max(Map.Entry.<String, Integer>comparingByValue().thenComparing(Map.Entry.comparingByKey(java.util.Comparator.reverseOrder())))
                    .orElseThrow().getKey());
        }
        out.sort(String.CASE_INSENSITIVE_ORDER.thenComparing(java.util.Comparator.naturalOrder()));
        return out;
    }

    /** The Suppliers page's figures over every supplier of the firm, in one statement. */
    @Transactional(readOnly = true)
    public SupplierSummary summary(Long shopId) {
        return named.queryForObject("SELECT COUNT(*), COUNT(*) FILTER (WHERE total_due > 0), COALESCE(SUM(total_due), 0)"
                + " FROM suppliers WHERE shop_id = :shopId", new MapSqlParameterSource("shopId", shopId),
                (rs, i) -> new SupplierSummary(rs.getLong(1), rs.getLong(2), rs.getBigDecimal(3)));
    }

    /** LIKE's pattern for text anywhere: a typed % or _ is searched for as itself (\ escapes in Postgres). */
    private static String contains(String text) {
        return "%" + text.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%";
    }

    private SupplierResponse row(ResultSet rs) throws SQLException {
        Timestamp paidAt = rs.getTimestamp("paid_at");
        return SupplierResponse.builder()
                .id(rs.getLong("id"))
                .name(rs.getString("name"))
                .phone(rs.getString("phone"))
                .gstin(rs.getString("gstin"))
                .company(rs.getString("company"))
                .extra(firmColumns.shown(rs.getString("extra")))
                .shopId(rs.getLong("shop_id"))
                .totalDue(rs.getBigDecimal("total_due"))
                .lastPaymentDate(paidAt != null ? paidAt.toInstant().toString() : null)
                .lastPaymentAmount(rs.getBigDecimal("amount"))
                .build();
    }

    public SupplierResponse getById(Long shopId, Long id) {
        return toResponse(findSupplier(shopId, id));
    }

    /**
     * Who added the supplier, who changed their details last, and every change to them: shown
     * on the supplier (payments to them are listed there already).
     */
    @Transactional(readOnly = true)
    public RecordHistory getHistory(Long shopId, Long id) {
        Supplier supplier = findSupplier(shopId, id);
        return activityQueryService.forRecord(shopId, "SUPPLIER", id, supplier.getCreatedAt(),
                ActivityAction.SUPPLIER_CREATED, List.of(ActivityAction.SUPPLIER_EDITED));
    }

    @Transactional
    public SupplierResponse create(Long shopId, SupplierRequest request) {
        Shop shop = shopRepository.findById(shopId).orElseThrow();
        Supplier supplier = Supplier.builder()
                .name(request.getName())
                .phone(request.getPhone())
                .gstin(request.getGstin())
                .company(request.getCompany())
                .shop(shop)
                .build();
        supplier.setExtra(firmColumns.merge(shopId, "suppliers", null, request.getExtra()));
        supplier = supplierRepository.save(supplier);
        Map<String, String> made = ActivityChanges.supplier(supplier);
        made.putAll(firmColumns.named(shopId, "suppliers", supplier.getExtra()));
        activity.record(shopId, ActivityAction.SUPPLIER_CREATED, "SUPPLIER", supplier.getId(), supplier.getName(),
                ActivityChanges.created(made));
        return toResponse(supplier);
    }

    @Transactional
    public SupplierResponse update(Long shopId, Long id, SupplierRequest request) {
        Supplier supplier = findSupplier(shopId, id);
        // The save writes every column, total_due included: re-read under a row lock so a
        // payment or purchase saved meanwhile isn't undone by the balance read above.
        entityManager.refresh(supplier, jakarta.persistence.LockModeType.PESSIMISTIC_WRITE);
        Map<String, String> before = ActivityChanges.supplier(supplier);
        before.putAll(firmColumns.named(shopId, "suppliers", supplier.getExtra()));
        supplier.setName(request.getName());
        supplier.setPhone(request.getPhone());
        supplier.setGstin(request.getGstin());
        supplier.setCompany(request.getCompany());
        if (request.getExtra() != null) {
            supplier.setExtra(firmColumns.merge(shopId, "suppliers", supplier.getExtra(), request.getExtra()));
        }
        Map<String, String> after = ActivityChanges.supplier(supplier);
        after.putAll(firmColumns.named(shopId, "suppliers", supplier.getExtra()));
        List<ActivityChanges.Change> changes = ActivityChanges.diff(before, after);
        if (!changes.isEmpty()) {
            activity.record(shopId, ActivityAction.SUPPLIER_EDITED, "SUPPLIER", supplier.getId(), supplier.getName(), changes);
        }
        return toResponse(supplierRepository.save(supplier));
    }

    /**
     * Deletes a supplier for good (the Owner, 5 Nov 2026), with its links to products. Only one nothing was
     * bought from, paid or planned to buy from, and with no balance: one with history is refused, so no
     * purchase or payment ever loses its supplier.
     */
    @Transactional
    public void delete(Long shopId, Long id) {
        Supplier supplier = supplierRepository.findByIdAndShopIdForUpdate(id, shopId)
                .orElseThrow(() -> new ResourceNotFoundException("Supplier not found"));
        Integer purchases = jdbc.queryForObject("SELECT count(*) FROM purchases WHERE supplier_id = ?", Integer.class, id);
        Integer payments = jdbc.queryForObject("SELECT count(*) FROM supplier_payments WHERE supplier_id = ?", Integer.class, id);
        Integer plans = jdbc.queryForObject("SELECT count(*) FROM purchase_plans WHERE supplier_id = ?", Integer.class, id);
        List<String> used = new ArrayList<>();
        if (purchases != null && purchases > 0) used.add(purchases + (purchases == 1 ? " purchase" : " purchases"));
        if (payments != null && payments > 0) used.add(payments + (payments == 1 ? " payment" : " payments"));
        if (plans != null && plans > 0) used.add(plans + (plans == 1 ? " purchase plan" : " purchase plans"));
        if (!used.isEmpty()) {
            throw new ConflictException(supplier.getName() + " has " + String.join(" and ", used)
                    + ", so it can't be deleted: its history keeps the supplier.");
        }
        if (supplier.getTotalDue() != null && supplier.getTotalDue().signum() != 0) {
            throw new ConflictException(supplier.getName() + " has a balance of " + ActivityChanges.rupees(supplier.getTotalDue().abs())
                    + ". Settle it before deleting the supplier.");
        }
        Map<String, String> was = ActivityChanges.supplier(supplier);
        jdbc.update("DELETE FROM product_suppliers WHERE supplier_id = ?", id);
        supplierRepository.delete(supplier);
        supplierRepository.flush();
        activity.record(shopId, ActivityAction.SUPPLIER_DELETED, "SUPPLIER", id, supplier.getName(), ActivityChanges.deleted(was));
    }

    /**
     * A payment to a supplier. It pays off the supplier's unpaid purchases oldest
     * first, so each purchase's due agrees with the supplier's balance (purchase
     * cancels and the Dues report rely on that). Anything left over (a balance older than any
     * purchase, e.g. an opening balance) just lowers the balance. Answers the supplier as the
     * Suppliers page lists them (new due, last payment), for its row to change in place.
     */
    @Transactional
    public SupplierResponse recordPayment(Long shopId, Long supplierId, Long userId, SupplierPaymentRequest request) {
        // Retried save (timeout, dropped reply, double tap): the payment already recorded stands
        // and nothing new is recorded. The lock makes a retry sent while the first is still
        // saving wait for it, then find it.
        String requestId = request.getClientRequestId();
        if (requestId != null) {
            advisoryLocks.lock("supplier-payment:" + shopId + ":" + requestId);
            if (supplierPaymentRepository.existsBySupplierIdAndSupplierShopIdAndClientRequestId(supplierId, shopId, requestId)) {
                return toResponse(findSupplier(shopId, supplierId));
            }
        }

        // The supplier first, then its open purchases (the order purchase saves and cancels use
        // too). A purchase saved for this supplier at the same moment is then either committed
        // and listed here, or waits for this payment.
        Supplier supplier = supplierRepository.findByIdAndShopIdForUpdate(supplierId, shopId)
                .orElseThrow(() -> new ResourceNotFoundException("Supplier not found"));
        User user = userRepository.findById(userId).orElseThrow();
        SupplierPayment.SupplierPaymentMode mode;
        try {
            mode = SupplierPayment.SupplierPaymentMode.valueOf(request.getPaymentMode().trim().toUpperCase());
        } catch (RuntimeException e) {
            throw new BadRequestException("Unknown payment mode: " + request.getPaymentMode());
        }
        // The day it was paid: today, or an earlier day (see PaymentDate). Only the day's own limits
        // apply: unlike a bill, a purchase keeps no dated payment rows to be listed before it.
        PaymentDate date = PaymentDate.of(request.getPaidOn());
        List<Purchase> open = purchaseRepository.findOpenBySupplierForUpdate(supplier.getId());

        BigDecimal amount = request.getAmount();
        if (amount.compareTo(supplier.getTotalDue()) > 0) {
            throw new BadRequestException("Payment amount exceeds total due");
        }
        // The part of the balance no purchase carries (e.g. an opening balance): the only thing a
        // payment can pay off besides purchases. There are no advance payments.
        BigDecimal onPurchases = open.stream().map(Purchase::getDueAmount).reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal offPurchases = supplier.getTotalDue().subtract(onPurchases).max(BigDecimal.ZERO);

        supplierPaymentRepository.save(SupplierPayment.builder()
                .supplier(supplier)
                .amount(amount)
                .paymentMode(mode)
                .paidBy(user)
                .notes(request.getNotes())
                .clientRequestId(requestId)
                .paidAt(date.at(null))
                .build());

        BigDecimal left = amount;
        for (Purchase purchase : open) {
            if (left.signum() <= 0) break;
            BigDecimal part = left.min(purchase.getDueAmount());
            purchase.setPaidAmount(purchase.getPaidAmount().add(part));
            purchase.setDueAmount(purchase.getDueAmount().subtract(part));
            left = left.subtract(part);
        }

        // The balance goes down by what the purchases took plus the rest, and the rest may only
        // pay off the balance no purchase carries: more would leave the balance below what the
        // purchases still show as due.
        if (left.compareTo(offPurchases) > 0) {
            throw new ConflictException("Rs " + left.toPlainString() + " of this payment matches no unpaid purchase."
                    + " Reload the supplier and try again.");
        }
        String dueBefore = ActivityChanges.rupees(supplier.getTotalDue());
        supplier.setTotalDue(supplier.getTotalDue().subtract(amount));
        supplierRepository.save(supplier);
        activity.record(shopId, ActivityAction.SUPPLIER_PAYMENT, "SUPPLIER", supplier.getId(),
                ActivityChanges.rupees(amount) + " " + ActivityChanges.label(mode.name()) + date.note() + " · " + supplier.getName(),
                List.of(new ActivityChanges.Change("Due", dueBefore, ActivityChanges.rupees(supplier.getTotalDue()))));
        return toResponse(supplier);
    }

    // Read-only transaction: the response reads the lazy paidBy user (open-in-view is off).
    @Transactional(readOnly = true)
    public List<SupplierPaymentResponse> getPaymentHistory(Long shopId, Long supplierId) {
        findSupplier(shopId, supplierId);
        return supplierPaymentRepository.findBySupplierIdOrderByPaidAtDesc(supplierId)
                .stream()
                .map(p -> SupplierPaymentResponse.builder()
                        .id(p.getId())
                        .amount(p.getAmount())
                        .paymentMode(p.getPaymentMode().name())
                        .paidByName(p.getPaidBy().getName())
                        .notes(p.getNotes())
                        .paidAt(p.getPaidAt().toString())
                        .build())
                .toList();
    }

    private Supplier findSupplier(Long shopId, Long id) {
        return supplierRepository.findByIdAndShopId(id, shopId)
                .orElseThrow(() -> new ResourceNotFoundException("Supplier not found"));
    }

    private SupplierResponse toResponse(Supplier s) {
        return toResponse(s, supplierPaymentRepository.findFirstBySupplierIdOrderByPaidAtDesc(s.getId()).orElse(null));
    }

    private SupplierResponse toResponse(Supplier s, SupplierPayment lastPayment) {
        List<String> sold = s.getId() == null ? null : companiesOf(s.getShop().getId(), List.of(s.getId())).get(s.getId());
        return SupplierResponse.builder()
                .id(s.getId())
                .name(s.getName())
                .phone(s.getPhone())
                .gstin(s.getGstin())
                .company(s.getCompany())
                .companies(withTyped(sold, s.getCompany()))
                .extra(firmColumns.shown(s.getExtra()))
                .shopId(s.getShop().getId())
                .totalDue(s.getTotalDue())
                .lastPaymentDate(lastPayment != null ? lastPayment.getPaidAt().toString() : null)
                .lastPaymentAmount(lastPayment != null ? lastPayment.getAmount() : null)
                .build();
    }
}
