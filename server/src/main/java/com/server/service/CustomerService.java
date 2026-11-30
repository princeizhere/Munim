package com.server.service;

import com.server.dto.activity.RecordHistory;
import com.server.dto.customer.CustomerBillHistoryResponse;
import com.server.dto.customer.CustomerBillResponse;
import com.server.dto.customer.CustomerPaymentRequest;
import com.server.dto.customer.CustomerPaymentResponse;
import com.server.dto.customer.CustomerRequest;
import com.server.dto.customer.CustomerResponse;
import com.server.dto.customer.CustomerSummary;
import com.server.exception.BadRequestException;
import com.server.exception.ConflictException;
import com.server.exception.ResourceNotFoundException;
import com.server.model.*;
import com.server.repository.*;
import com.server.util.Picks;
import com.server.util.BusinessZone;
import com.server.util.Hinglish;
import com.server.util.MultiRowInsert;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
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
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.YearMonth;
import java.util.*;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class CustomerService {

    private final CustomerRepository customerRepository;
    private final CustomerPaymentRepository customerPaymentRepository;
    private final ShopRepository shopRepository;
    private final UserRepository userRepository;
    private final BillRepository billRepository;
    private final PaymentRepository paymentRepository;
    private final CustomerOpeningDueRepository openingDueRepository;
    private final OpeningDuePaymentRepository openingDuePaymentRepository;
    private final AdvisoryLocks advisoryLocks;
    private final ActivityService activity;
    private final ActivityQueryService activityQueryService;
    private final JdbcTemplate jdbc;
    private final NamedParameterJdbcTemplate named;
    private final FirmColumnsService firmColumns;

    // ── Lists: the Customers page and every customer picker, a page at a time ───────────────────

    /** A customer as the lists show them, with their last payment (lp): read by {@link #row}. */
    private static final String ROW = "c.id, c.name, c.phone, c.city, c.shop_id, COALESCE(c.total_due, 0) AS total_due,"
            + " c.notes, c.extra, lp.paid_at, lp.amount";
    /** Each listed customer's last payment, through ix_customer_payments_customer (only for the rows shown). */
    private static final String LAST_PAYMENT = " LEFT JOIN LATERAL (SELECT paid_at, amount FROM customer_payments"
            + " WHERE customer_id = c.id ORDER BY paid_at DESC, id DESC LIMIT 1) lp ON true";
    /** The most cities the City filter lists. */
    static final int MAX_CITIES = 1000;

    /**
     * One page of the firm's customers, A to Z, with each one's last payment: the Customers page,
     * Take Order and every customer picker read this, never the whole list. {@code q} and
     * {@code cities} as in {@link #filter}. The page and its count in one statement (ix_customers_shop_name
     * gives the order); the count apart only for a page past the end.
     */
    @Transactional(readOnly = true)
    public Page<CustomerResponse> list(Long shopId, String q, List<String> cities, Pageable pageable) {
        MapSqlParameterSource params = new MapSqlParameterSource()
                .addValue("limit", pageable.getPageSize()).addValue("offset", pageable.getOffset());
        String where = filter(params, shopId, q, cities);
        List<CustomerResponse> rows = new ArrayList<>();
        long[] total = {0};
        named.query("SELECT " + ROW + ", (SELECT COUNT(*) FROM customers c WHERE " + where + ") AS total"
                + " FROM (SELECT c.id FROM customers c WHERE " + where
                + " ORDER BY lower(c.name), c.id LIMIT :limit OFFSET :offset) p JOIN customers c ON c.id = p.id"
                + LAST_PAYMENT + " ORDER BY lower(c.name), c.id", params, rs -> {
                    rows.add(row(rs));
                    total[0] = rs.getLong("total");
                });
        if (rows.isEmpty() && pageable.getOffset() > 0) {
            Long count = named.queryForObject("SELECT COUNT(*) FROM customers c WHERE " + where, params, Long.class);
            total[0] = count != null ? count : 0;
        }
        return new PageImpl<>(rows, pageable, total[0]);
    }

    /**
     * The Customers page's figures over the customers {@code q} finds (all with none), in one statement.
     * What's owed counts only those who owe: an advance (a balance below zero) isn't taken off it.
     */
    @Transactional(readOnly = true)
    public CustomerSummary summary(Long shopId, String q) {
        MapSqlParameterSource params = new MapSqlParameterSource();
        String where = filter(params, shopId, q, null);
        return named.queryForObject("SELECT COUNT(*), COUNT(*) FILTER (WHERE c.total_due > 0),"
                + " COALESCE(SUM(c.total_due) FILTER (WHERE c.total_due > 0), 0)"
                + " FROM customers c WHERE " + where, params,
                (rs, i) -> new CustomerSummary(rs.getLong(1), rs.getLong(2), rs.getBigDecimal(3)));
    }

    /**
     * The cities of the customers {@code q} finds, for the City filter: each spelling once, A to Z
     * (the page counts "Indore" and "indore " as one), at most {@link #MAX_CITIES}.
     */
    @Transactional(readOnly = true)
    public List<String> cities(Long shopId, String q) {
        MapSqlParameterSource params = new MapSqlParameterSource().addValue("max", MAX_CITIES);
        String where = filter(params, shopId, q, null);
        return named.queryForList("SELECT DISTINCT btrim(c.city) FROM customers c WHERE " + where
                + " AND btrim(c.city) <> '' ORDER BY 1 LIMIT :max", params, String.class);
    }

    /**
     * What a customer picker shows before anything is typed: the customers of the firm's latest
     * 500 bills, most recently billed first, then A to Z up to {@code size} (at most 50). One small
     * read (ix_bills_shop_created), and the A to Z one only when those bills name too few customers.
     */
    @Transactional(readOnly = true)
    public List<CustomerResponse> recent(Long shopId, int size) {
        int n = Math.min(Math.max(1, size), 50);
        MapSqlParameterSource params = new MapSqlParameterSource().addValue("shopId", shopId).addValue("n", n);
        List<CustomerResponse> out = new ArrayList<>(named.query("SELECT " + ROW
                + " FROM (SELECT customer_id, MAX(created_at) AS at FROM (SELECT customer_id, created_at FROM bills"
                + " WHERE shop_id = :shopId AND customer_id IS NOT NULL ORDER BY created_at DESC LIMIT 500) b"
                + " GROUP BY customer_id ORDER BY at DESC LIMIT :n) r"
                + " JOIN customers c ON c.id = r.customer_id AND c.shop_id = :shopId" + LAST_PAYMENT
                + " ORDER BY r.at DESC", params, (rs, i) -> row(rs)));
        if (out.size() < n) {
            Set<Long> listed = out.stream().map(CustomerResponse::getId).collect(Collectors.toSet());
            for (CustomerResponse c : list(shopId, null, null, PageRequest.of(0, n)).getContent()) {
                if (out.size() < n && listed.add(c.getId())) out.add(c);
            }
        }
        return out;
    }

    /**
     * The firm's customers a search and a City filter keep, as SQL on customers {@code c}:
     * <ul>
     *   <li>{@code q} (spaces tidied, any capitals): the name or city has it; Hindi typed in
     *       Devanagari also finds the name in English letters ("रमेश" finds Ramesh Traders,
     *       Hinglish#toRoman); with 3 or more digits, the phone has them (a 91 or 0 in front
     *       dropped). The trigram indexes on name, city and phone serve it.</li>
     *   <li>{@code cities}: any of these cities (none: every city), case and extra spaces ignored
     *       ("indore " is Indore).</li>
     * </ul>
     */
    private static String filter(MapSqlParameterSource params, Long shopId, String q, List<String> cities) {
        params.addValue("shopId", shopId);
        StringBuilder where = new StringBuilder("c.shop_id = :shopId");
        String text = collapse(q);
        if (text != null) {
            String lower = text.toLowerCase(Locale.ROOT);
            params.addValue("text", contains(lower));
            where.append(" AND (lower(c.name) LIKE :text OR lower(c.city) LIKE :text");
            // The firm's own columns' values (16 Nov 2026).
            where.append(" OR (c.extra IS NOT NULL AND EXISTS (SELECT 1 FROM jsonb_each_text(c.extra::jsonb) e WHERE lower(e.value) LIKE :text))");
            String roman = collapse(Hinglish.toRoman(text));
            if (roman != null && !roman.toLowerCase(Locale.ROOT).equals(lower)) {
                params.addValue("roman", contains(roman.toLowerCase(Locale.ROOT)));
                where.append(" OR lower(c.name) LIKE :roman");
            }
            String digits = phoneDigits(text);
            if (digits.length() >= 3) {
                params.addValue("digits", contains(digits));
                where.append(" OR c.phone LIKE :digits");
            }
            where.append(')');
        }
        List<String> places = new ArrayList<>();
        if (cities != null) {
            for (String c : cities) {
                String place = collapse(c);
                if (place != null) places.add(place.toLowerCase(Locale.ROOT));
            }
        }
        places = Picks.texts(places);
        if (!places.isEmpty()) {
            params.addValue("cities", places);
            where.append(" AND lower(btrim(regexp_replace(c.city, '\\s+', ' ', 'g'))) IN (:cities)");
        }
        return where.toString();
    }

    /** LIKE's pattern for text anywhere: a typed % or _ is searched for as itself (\ escapes in Postgres). */
    private static String contains(String text) {
        return "%" + text.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%";
    }

    private CustomerResponse row(ResultSet rs) throws SQLException {
        Timestamp paidAt = rs.getTimestamp("paid_at");
        return CustomerResponse.builder()
                .id(rs.getLong("id"))
                .name(rs.getString("name"))
                .phone(rs.getString("phone"))
                .city(rs.getString("city"))
                .shopId(rs.getLong("shop_id"))
                .totalDue(rs.getBigDecimal("total_due"))
                .notes(rs.getString("notes"))
                .extra(firmColumns.shown(rs.getString("extra")))
                .lastPaymentDate(paidAt != null ? paidAt.toInstant().toString() : null)
                .lastPaymentAmount(rs.getBigDecimal("amount"))
                .build();
    }

    public CustomerResponse getById(Long shopId, Long id) {
        Customer c = findCustomer(shopId, id);
        Map<Long, CustomerPayment> lastPayments = getLastPayments(List.of(c));
        return toResponse(c, lastPayments.get(c.getId()));
    }

    /**
     * Who added the customer, who changed their details or opening dues last, and every such
     * change: shown on the customer (their payments are listed there already).
     */
    @Transactional(readOnly = true)
    public RecordHistory getHistory(Long shopId, Long id) {
        Customer customer = findCustomer(shopId, id);
        return activityQueryService.forRecord(shopId, "CUSTOMER", id, customer.getCreatedAt(),
                ActivityAction.CUSTOMER_CREATED, List.of(ActivityAction.CUSTOMER_EDITED,
                        ActivityAction.OPENING_DUE_ADDED, ActivityAction.OPENING_DUE_EDITED, ActivityAction.OPENING_DUE_DELETED,
                        ActivityAction.CUSTOMER_WHATSAPP_STOPPED, ActivityAction.CUSTOMER_WHATSAPP_RESUMED,
                        ActivityAction.CUSTOMER_WHATSAPP_OPTED_IN, ActivityAction.CUSTOMER_PAYMENT_MOVED));
    }

    @Transactional
    public CustomerResponse create(Long shopId, CustomerRequest request) {
        // The signed-in firm: only its id is needed for the new row, so it isn't read.
        Shop shop = shopRepository.getReferenceById(shopId);
        Clean in = clean(request);
        lockPhone(shopId, in);
        rejectDuplicate(shopId, null, in);
        Customer customer = Customer.builder()
                .name(in.name())
                .phone(in.phone())
                .city(in.city())
                .notes(collapse(request.getNotes()))
                .shop(shop)
                .build();
        customer.setExtra(firmColumns.merge(shopId, "customers", null, request.getExtra()));
        customer = customerRepository.save(customer);
        Map<String, String> made = ActivityChanges.customer(customer);
        made.putAll(firmColumns.named(shopId, "customers", customer.getExtra()));
        activity.record(shopId, ActivityAction.CUSTOMER_CREATED, "CUSTOMER", customer.getId(), customer.getName(),
                ActivityChanges.created(made));
        return toResponse(customer, null);
    }

    @Transactional
    public CustomerResponse update(Long shopId, Long id, CustomerRequest request) {
        Clean in = clean(request);
        lockPhone(shopId, in);
        // Read once, under a row lock (after the phone's lock, as before): the save writes every
        // column, total_due included, so a payment or bill saved meanwhile isn't undone by it.
        Customer customer = customerRepository.findByIdAndShopIdForUpdate(id, shopId)
                .orElseThrow(() -> new ResourceNotFoundException("Customer not found"));
        rejectDuplicate(shopId, id, in);
        Map<String, String> before = ActivityChanges.customer(customer);
        before.putAll(firmColumns.named(shopId, "customers", customer.getExtra()));
        customer.setName(in.name());
        customer.setPhone(in.phone());
        customer.setCity(in.city());
        // The form no longer edits notes; keep what's stored unless a caller sends them.
        if (request.getNotes() != null) customer.setNotes(collapse(request.getNotes()));
        if (request.getExtra() != null) {
            customer.setExtra(firmColumns.merge(shopId, "customers", customer.getExtra(), request.getExtra()));
        }
        Map<String, String> after = ActivityChanges.customer(customer);
        after.putAll(firmColumns.named(shopId, "customers", customer.getExtra()));
        List<ActivityChanges.Change> changes = ActivityChanges.diff(before, after);
        if (!changes.isEmpty()) {
            activity.record(shopId, ActivityAction.CUSTOMER_EDITED, "CUSTOMER", customer.getId(), customer.getName(), changes);
        }
        return toResponse(customerRepository.save(customer), null);
    }

    /**
     * A payment taken on the Customers page, entered one of two ways (kept on the payment):
     * <ul>
     *   <li><b>Lump sum</b> (the default): pays off the customer's unpaid bills and opening dues
     *       oldest first ({@link OpenDues}): each one it covers is cleared and the next gets what's
     *       left. Beyond them it can only pay the balance no bill or opening due carries (an old
     *       lump opening balance); a payment is never taken as an advance (an advance is only money
     *       of a bill moved, deleted or cancelled: CustomerPaymentShares).</li>
     *   <li><b>Bill by bill</b>: pays one bill or opening due, the one picked, or with none picked
     *       the one whose due is exactly the amount (the oldest of several, until the owner decides).
     *       Never one guessed from a different amount, and nothing spreads to the others.</li>
     * </ul>
     * Each bill or opening due it reaches gets a row linked to this payment ({@link Payment},
     * {@link OpeningDuePayment}), so bill dues, returns, cancels and the Dues report all agree with
     * the customer's balance, and the payment shows what it paid. The payment is dated the day
     * picked (today when none is sent), and so are its rows ({@link PaymentDate}). Bill by bill
     * can't be dated before the bill or opening due it pays. A lump sum is never refused for its
     * date (30 Oct 2026): what's left after the older dues goes on newer ones, also ones made after
     * the day picked, and its row on such a newer one is stored just after that one was made
     * ({@link PaymentDate#onto}).
     */
    @Transactional
    public CustomerPaymentResponse recordPayment(Long shopId, Long customerId, Long userId, CustomerPaymentRequest request) {
        // Retried save (timeout, dropped reply, double tap): the payment already recorded stands
        // and nothing new is recorded. The lock makes a retry sent while the first is still
        // saving wait for it, then find it.
        String requestId = request.getClientRequestId();
        if (requestId != null) {
            advisoryLocks.lock("customer-payment:" + shopId + ":" + requestId);
            Optional<CustomerPayment> existing = customerPaymentRepository
                    .findFirstByCustomerIdAndCustomerShopIdAndClientRequestId(customerId, shopId, requestId);
            if (existing.isPresent()) return paymentResponses(List.of(existing.get())).get(0);
        }

        // The customer first, then its open bills and opening dues (the order bill saves, edits,
        // payments, returns, cancels and dues imports use too). A bill saved for this customer at
        // the same moment is then either committed and listed here, or waits for this payment: the
        // payment can't come off the balance while the bill it should pay isn't in the list.
        Customer customer = customerRepository.findByIdAndShopIdForUpdate(customerId, shopId)
                .orElseThrow(() -> new ResourceNotFoundException("Customer not found"));
        User user = userRepository.findById(userId).orElseThrow();
        Payment.PaymentMode mode = parseMode(request.getPaymentMode());
        PaymentDate date = PaymentDate.of(request.getPaidOn());
        boolean billByBill = CustomerPayment.Allocation.BILL_BY_BILL.name().equals(request.getAllocation());
        List<Bill> openBills = billRepository.findOpenByCustomerForUpdate(customer.getId());
        List<OpenDues.Item> open = OpenDues.queue(openBills, openingDueRepository.findOpenByCustomerForUpdate(customer.getId()));

        BigDecimal amount = request.getAmount();
        if (customer.getTotalDue().signum() < 0) {
            throw new BadRequestException(customer.getName() + " owes nothing: they have "
                    + ActivityChanges.rupees(customer.getTotalDue().negate()) + " as advance.");
        }
        if (amount.compareTo(customer.getTotalDue()) > 0) {
            throw new BadRequestException("Payment amount exceeds total due of Rs " + customer.getTotalDue());
        }
        List<OpenDues.Item> pays;
        if (billByBill) {
            pays = List.of(pick(open, request, amount, customer));
        } else if (request.getBillId() != null || request.getOpeningDueId() != null) {
            throw new BadRequestException("A lump sum clears the oldest dues first. To pay one bill, choose Bill by bill.");
        } else {
            pays = open;
        }
        // The part of the balance no bill or opening due carries (an old lump opening balance):
        // the only thing a payment can pay off besides them. A payment is never kept as advance.
        BigDecimal onOpen = open.stream().map(OpenDues.Item::due).reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal offOpen = customer.getTotalDue().subtract(onOpen).max(BigDecimal.ZERO);
        // Bill by bill can't be dated before the one it pays; a lump sum may reach newer ones (30 Oct
        // 2026). The payment is stored on its day, after the newest bill it pays that was made by
        // then (see PaymentDate): a newer bill doesn't move it off the day picked.
        Instant latestBill = null;
        BigDecimal reach = amount;
        for (OpenDues.Item item : pays) {
            if (reach.signum() <= 0) break;
            if (billByBill) date.notBefore(item.date());
            if (item.bill() != null && date.covers(item.date())
                    && (latestBill == null || item.bill().getCreatedAt().isAfter(latestBill))) {
                latestBill = item.bill().getCreatedAt();
            }
            reach = reach.subtract(reach.min(item.due()));
        }

        CustomerPayment payment = customerPaymentRepository.save(CustomerPayment.builder()
                .customer(customer)
                .amount(amount)
                .paymentMode(mode)
                .receivedBy(user)
                .notes(request.getNotes())
                .clientRequestId(requestId)
                .allocation(billByBill ? CustomerPayment.Allocation.BILL_BY_BILL : CustomerPayment.Allocation.LUMP_SUM)
                .paidAt(date.at(latestBill))
                .build());

        String note = billByBill ? "Paid on the Customers page, bill by bill"
                : "Part of a payment of Rs " + amount.toPlainString() + " taken on the Customers page";
        BigDecimal left = amount;
        List<CustomerPaymentResponse.PaidTo> paid = new ArrayList<>();
        List<Payment> onBills = new ArrayList<>();
        List<OpeningDuePayment> onOpeningDues = new ArrayList<>();
        for (OpenDues.Item item : pays) {
            if (left.signum() <= 0) break;
            BigDecimal part = left.min(item.due());
            // The payment's moment, or just after a newer bill or opening due a lump sum reaches.
            Instant at = date.onto(payment.getPaidAt(), item);
            if (item.bill() != null) {
                onBills.add(Payment.builder()
                        .bill(item.bill())
                        .amount(part)
                        .paymentMode(mode)
                        .receivedBy(user)
                        .paidAt(at)
                        .customerPayment(payment)
                        .notes(note)
                        .build());
            } else {
                onOpeningDues.add(OpeningDuePayment.builder()
                        .openingDue(item.openingDue())
                        .customerPayment(payment)
                        .amount(part)
                        .paidAt(at)
                        .build());
            }
            item.pay(part);
            left = left.subtract(part);
            paid.add(paidTo(item, part, item.due().signum() == 0));
        }
        // Each bill's and opening due's share in one statement each (through JPA every row would take a
        // round trip of its own: their ids are made by the database). Nothing reads them back here.
        MultiRowInsert.insert(jdbc, "payments", "bill_id, shop_id, amount, payment_mode, received_by, paid_at, customer_payment_id, notes",
                onBills, (ps, at, p) -> {
                    ps.setLong(at++, p.getBill().getId());
                    ps.setLong(at++, shopId);
                    ps.setBigDecimal(at++, p.getAmount());
                    ps.setString(at++, p.getPaymentMode().name());
                    ps.setLong(at++, p.getReceivedBy().getId());
                    ps.setObject(at++, p.getPaidAt().atOffset(ZoneOffset.UTC));
                    ps.setLong(at++, p.getCustomerPayment().getId());
                    ps.setString(at++, p.getNotes());
                    return at;
                });
        MultiRowInsert.insert(jdbc, "opening_due_payments", "opening_due_id, customer_payment_id, amount, paid_at",
                onOpeningDues, (ps, at, p) -> {
                    ps.setLong(at++, p.getOpeningDue().getId());
                    ps.setLong(at++, p.getCustomerPayment().getId());
                    ps.setBigDecimal(at++, p.getAmount());
                    ps.setObject(at++, p.getPaidAt().atOffset(ZoneOffset.UTC));
                    return at;
                });

        // The balance goes down by what the bills and opening dues took plus the rest, and the
        // rest may only pay off the balance none of them carries: more would leave the balance
        // below what they still show as due.
        if (left.compareTo(offOpen) > 0) {
            throw new ConflictException("Rs " + left.toPlainString() + " of this payment matches no unpaid bill."
                    + " Reload the customer and try again.");
        }
        if (left.signum() > 0) paid.add(new CustomerPaymentResponse.PaidTo("BALANCE", null, null, null, left, null));
        String dueBefore = ActivityChanges.rupees(customer.getTotalDue());
        customer.setTotalDue(customer.getTotalDue().subtract(amount));
        customerRepository.save(customer);
        List<ActivityChanges.Change> changes = new ArrayList<>();
        changes.add(new ActivityChanges.Change("Due", dueBefore, ActivityChanges.rupees(customer.getTotalDue())));
        changes.add(new ActivityChanges.Change("Paid", null, ActivityChanges.cut(String.join(", ",
                paid.stream().map(CustomerService::describe).toList()))));
        activity.record(shopId, ActivityAction.CUSTOMER_PAYMENT, "CUSTOMER", customer.getId(),
                ActivityChanges.rupees(amount) + " " + ActivityChanges.label(mode.name())
                        + (billByBill ? " · bill by bill" : "") + date.note() + " · " + customer.getName(),
                changes);
        CustomerPaymentResponse out = paymentResponse(payment, paid);
        out.setCustomerDue(customer.getTotalDue());
        return out;
    }

    /**
     * The bill or opening due a bill-by-bill payment is for: the one picked, which must have at
     * least the amount due; or, with none picked, the one whose due is exactly the amount (the
     * oldest of several). An amount that matches none is refused, never spread or guessed.
     */
    private static OpenDues.Item pick(List<OpenDues.Item> open, CustomerPaymentRequest request, BigDecimal amount,
                                      Customer customer) {
        if (request.getBillId() != null && request.getOpeningDueId() != null) {
            throw new BadRequestException("Pick one bill or one opening due");
        }
        if (request.getBillId() == null && request.getOpeningDueId() == null) {
            return open.stream().filter(i -> i.due().compareTo(amount) == 0).findFirst()
                    .orElseThrow(() -> new BadRequestException("No bill or opening due of " + customer.getName()
                            + " has exactly " + ActivityChanges.rupees(amount) + " due. Pick the bill, or pay it as a lump sum."));
        }
        boolean bill = request.getBillId() != null;
        Long id = bill ? request.getBillId() : request.getOpeningDueId();
        String kind = bill ? OpenDues.Item.BILL : OpenDues.Item.OPENING_DUE;
        OpenDues.Item item = open.stream().filter(i -> i.kind().equals(kind) && i.id().equals(id)).findFirst()
                .orElseThrow(() -> new BadRequestException("That " + (bill ? "bill" : "opening due") + " isn't one of "
                        + customer.getName() + "'s unpaid ones. Reload and pick again."));
        if (amount.compareTo(item.due()) > 0) {
            throw new BadRequestException(ActivityChanges.rupees(amount) + " is more than the "
                    + ActivityChanges.rupees(item.due()) + " due on " + item.label() + ".");
        }
        return item;
    }

    private static CustomerPaymentResponse.PaidTo paidTo(OpenDues.Item item, BigDecimal part, Boolean cleared) {
        return new CustomerPaymentResponse.PaidTo(item.kind(), item.id(), item.reference(),
                item.date() != null ? item.date().toString() : null, part, cleared);
    }

    /** "bill 27-10-26-0003 cleared", "Rs 4,000 on opening due 140", "Rs 500 on the older balance". */
    private static String describe(CustomerPaymentResponse.PaidTo p) {
        if ("BALANCE".equals(p.kind())) return ActivityChanges.rupees(p.amount()) + " on the older balance";
        String what = (OpenDues.Item.BILL.equals(p.kind()) ? "bill " : "opening due ")
                + (p.reference() != null ? p.reference() : p.date() != null ? "of " + p.date() : "with no number");
        return Boolean.TRUE.equals(p.cleared()) ? what + " cleared" : ActivityChanges.rupees(p.amount()) + " on " + what;
    }

    private static Payment.PaymentMode parseMode(String mode) {
        try {
            return Payment.PaymentMode.valueOf(mode.trim().toUpperCase());
        } catch (RuntimeException e) {
            throw new BadRequestException("Unknown payment mode: " + mode);
        }
    }

    /**
     * Bill History: the customer's bills counted (cancelled ones too, and apart), their total
     * (cancelled bills left out), what's still due on their opening dues, and the same per month
     * of the shop's calendar, newest first. A deleted bill is gone, so it's never counted.
     */
    public CustomerBillHistoryResponse getBillHistory(Long shopId, Long customerId) {
        findCustomer(shopId, customerId);
        Map<YearMonth, MonthTally> months = new TreeMap<>(Comparator.reverseOrder());
        MonthTally all = new MonthTally();
        for (BillRepository.BillFigures b : billRepository.findFiguresByCustomer(customerId, shopId)) {
            YearMonth month = YearMonth.from(b.getCreatedAt().atZone(BusinessZone.ZONE));
            boolean active = b.getStatus() == Bill.BillStatus.ACTIVE;
            all.add(active, b.getTotalAmount());
            months.computeIfAbsent(month, m -> new MonthTally()).add(active, b.getTotalAmount());
        }
        return new CustomerBillHistoryResponse(all.count, all.cancelled, all.total,
                openingDueRepository.sumDueByCustomer(customerId),
                months.entrySet().stream()
                        .map(e -> new CustomerBillHistoryResponse.Month(e.getKey().toString(),
                                e.getValue().count, e.getValue().cancelled, e.getValue().total))
                        .toList());
    }

    /** Bill History: the customer's bills made in {@code month} (the shop's calendar), newest first, with who made each. */
    @Transactional(readOnly = true)
    public List<CustomerBillResponse> getBillsIn(Long shopId, Long customerId, YearMonth month) {
        findCustomer(shopId, customerId);
        Instant from = month.atDay(1).atStartOfDay(BusinessZone.ZONE).toInstant();
        Instant to = month.plusMonths(1).atDay(1).atStartOfDay(BusinessZone.ZONE).toInstant();
        return billRepository.findByCustomerBetween(customerId, shopId, from, to).stream()
                .map(b -> new CustomerBillResponse(b.getId(), b.getBillNumber(), b.getCreatedAt().toString(),
                        b.getCreatedBy() != null ? b.getCreatedBy().getName() : null,
                        b.getTotalAmount(), b.getPaidAmount(), b.getDueAmount(), b.getReturnedAmount(),
                        b.getStatus().name()))
                .toList();
    }

    /** Bills counted, cancelled ones also apart, and the total of the rest. */
    private static final class MonthTally {
        long count;
        long cancelled;
        BigDecimal total = BigDecimal.ZERO;

        void add(boolean active, BigDecimal amount) {
            count++;
            if (active) total = total.add(amount);
            else cancelled++;
        }
    }

    // Read-only transaction: the response reads the lazy receivedBy user (open-in-view is off).
    @Transactional(readOnly = true)
    public List<CustomerPaymentResponse> getPaymentHistory(Long shopId, Long customerId) {
        findCustomer(shopId, customerId);
        return paymentResponses(customerPaymentRepository.findByCustomerIdOrderByPaidAtDesc(customerId));
    }

    /**
     * Payments as the Customers page lists them: how each was entered (lump sum or bill by bill)
     * and what it paid, oldest bill or opening due first. "Cleared" means this payment cleared it:
     * a bill now fully paid whose last payment this was, or an opening due whose payments add up
     * to its amount with this one. "Last" is the order they were recorded in, not their dates: a
     * payment for an earlier day, or a lump sum's row on a newer bill, can be dated before or after
     * one recorded earlier.
     */
    private List<CustomerPaymentResponse> paymentResponses(List<CustomerPayment> payments) {
        if (payments.isEmpty()) return List.of();
        List<Long> ids = payments.stream().map(CustomerPayment::getId).toList();
        record Share(OpenDues.Item item, CustomerPaymentResponse.PaidTo paid) {}
        Map<Long, List<Share>> shares = new HashMap<>();
        for (Payment p : paymentRepository.findByCustomerPaymentIdIn(ids)) {
            Bill bill = p.getBill();
            boolean last = bill.getPayments().stream()
                    .max(Comparator.comparing(Payment::getId))
                    .map(x -> x.getId().equals(p.getId())).orElse(false);
            boolean cleared = last && bill.getStatus() == Bill.BillStatus.ACTIVE && bill.getDueAmount().signum() == 0;
            OpenDues.Item item = new OpenDues.Item(bill, null);
            shares.computeIfAbsent(p.getCustomerPayment().getId(), k -> new ArrayList<>())
                    .add(new Share(item, paidTo(item, p.getAmount(), cleared)));
        }
        List<OpeningDuePayment> dueRows = openingDuePaymentRepository.findByCustomerPaymentIdIn(ids);
        Map<Long, BigDecimal> paidSoFar = new HashMap<>();
        Map<Long, BigDecimal> paidThrough = new HashMap<>(); // per row: the due's payments up to and with it
        if (!dueRows.isEmpty()) {
            List<OpeningDuePayment> all = new ArrayList<>(openingDuePaymentRepository.findByOpeningDueIdInOrderByPaidAtAsc(
                    dueRows.stream().map(r -> r.getOpeningDue().getId()).distinct().toList()));
            all.sort(Comparator.comparing(OpeningDuePayment::getId));
            for (OpeningDuePayment r : all) {
                BigDecimal sum = paidSoFar.merge(r.getOpeningDue().getId(), r.getAmount(), BigDecimal::add);
                paidThrough.put(r.getId(), sum);
            }
        }
        for (OpeningDuePayment r : dueRows) {
            CustomerOpeningDue due = r.getOpeningDue();
            boolean cleared = paidThrough.getOrDefault(r.getId(), BigDecimal.ZERO).compareTo(due.getAmount()) >= 0;
            OpenDues.Item item = new OpenDues.Item(null, due);
            shares.computeIfAbsent(r.getCustomerPayment().getId(), k -> new ArrayList<>())
                    .add(new Share(item, paidTo(item, r.getAmount(), cleared)));
        }
        List<CustomerPaymentResponse> out = new ArrayList<>();
        for (CustomerPayment p : payments) {
            List<Share> mine = new ArrayList<>(shares.getOrDefault(p.getId(), List.of()));
            mine.sort(Comparator.comparing(Share::item, OpenDues.OLDEST_FIRST));
            List<CustomerPaymentResponse.PaidTo> paid = new ArrayList<>(mine.stream().map(Share::paid).toList());
            // The rest: the older balance it paid, and what it still keeps as advance.
            BigDecimal advance = p.getUnapplied() != null ? p.getUnapplied() : BigDecimal.ZERO;
            BigDecimal rest = p.getAmount().subtract(advance).subtract(paid.stream().map(CustomerPaymentResponse.PaidTo::amount)
                    .reduce(BigDecimal.ZERO, BigDecimal::add));
            if (rest.signum() > 0) paid.add(new CustomerPaymentResponse.PaidTo("BALANCE", null, null, null, rest, null));
            if (advance.signum() > 0) paid.add(new CustomerPaymentResponse.PaidTo("ADVANCE", null, null, null, advance, null));
            out.add(paymentResponse(p, paid));
        }
        return out;
    }

    private static CustomerPaymentResponse paymentResponse(CustomerPayment p, List<CustomerPaymentResponse.PaidTo> paid) {
        return CustomerPaymentResponse.builder()
                .id(p.getId())
                .amount(p.getAmount())
                .paymentMode(p.getPaymentMode().name())
                .receivedByName(p.getReceivedBy().getName())
                .notes(p.getNotes())
                .paidAt(p.getPaidAt().toString())
                .allocation((p.getAllocation() != null ? p.getAllocation() : CustomerPayment.Allocation.LUMP_SUM).name())
                .paidTo(paid)
                .build();
    }

    private Customer findCustomer(Long shopId, Long id) {
        return customerRepository.findByIdAndShopId(id, shopId)
                .orElseThrow(() -> new ResourceNotFoundException("Customer not found"));
    }

    private Map<Long, CustomerPayment> getLastPayments(List<Customer> customers) {
        if (customers.isEmpty()) return Map.of();
        List<Long> ids = customers.stream().map(Customer::getId).toList();
        List<CustomerPayment> payments = customerPaymentRepository.findLatestByCustomerIdIn(ids);
        Map<Long, CustomerPayment> map = new LinkedHashMap<>();
        for (CustomerPayment p : payments) {
            map.putIfAbsent(p.getCustomer().getId(), p);
        }
        return map;
    }

    private CustomerResponse toResponse(Customer c, CustomerPayment lastPayment) {
        return CustomerResponse.builder()
                .id(c.getId())
                .name(c.getName())
                .phone(c.getPhone())
                .city(c.getCity())
                .shopId(c.getShop().getId())
                .totalDue(c.getTotalDue())
                .notes(c.getNotes())
                .extra(firmColumns.shown(c.getExtra()))
                .lastPaymentDate(lastPayment != null ? lastPayment.getPaidAt().toString() : null)
                .lastPaymentAmount(lastPayment != null ? lastPayment.getAmount() : null)
                .build();
    }

    // ── Input clean-up shared by create and update ─────────────────────────

    private record Clean(String name, String phone, String city) {}

    /** Trims and collapses spaces; phone becomes 10 digits (a +91 / 0 prefix is dropped) or null. */
    private Clean clean(CustomerRequest r) {
        String name = collapse(r.getName());
        if (name == null) throw new BadRequestException("Customer name is required");
        String phone = phoneDigits(r.getPhone());
        if (phone.isEmpty()) phone = null;
        else if (phone.length() != 10) throw new BadRequestException("Phone number must be 10 digits");
        return new Clean(name, phone, collapse(r.getCity()));
    }

    /**
     * Saves for one phone number take turns, so two at once can't
     * both pass {@link #rejectDuplicate} and add the same number twice.
     */
    private void lockPhone(Long shopId, Clean in) {
        if (in.phone() != null) advisoryLocks.lockCustomerPhone(shopId, in.phone());
    }

    /**
     * Blocks a second customer with the same phone number, or with the same
     * name in the same city. Names and cities are compared ignoring case and
     * extra spaces, so "Sharma Kirana" / "sharma  kirana" count as the same.
     */
    private void rejectDuplicate(Long shopId, Long selfId, Clean in) {
        // Only the customers that can clash (same phone, or same name) are read, not the whole list.
        for (Customer c : customerRepository.findClashCandidates(shopId, in.name(), in.phone() != null ? in.phone() : "-")) {
            if (c.getId().equals(selfId)) continue;
            if (in.phone() != null && in.phone().equals(phoneDigits(c.getPhone()))) {
                throw new BadRequestException("This phone number already belongs to " + c.getName());
            }
            if (in.name().equalsIgnoreCase(collapse(c.getName()))
                    && Objects.equals(lower(in.city()), lower(collapse(c.getCity())))) {
                throw new BadRequestException("A customer named " + c.getName()
                        + (c.getCity() != null ? " in " + c.getCity() : "") + " already exists");
            }
        }
    }

    private static String collapse(String v) {
        if (v == null) return null;
        String t = v.trim().replaceAll("\\s+", " ");
        return t.isEmpty() ? null : t;
    }

    private static String lower(String v) {
        return v == null ? null : v.toLowerCase(Locale.ROOT);
    }

    private static String phoneDigits(String v) {
        if (v == null) return "";
        String d = v.replaceAll("\\D", "");
        if (d.length() == 12 && d.startsWith("91")) d = d.substring(2);
        else if (d.length() == 11 && d.startsWith("0")) d = d.substring(1);
        return d;
    }
}
