package com.server.service;

import com.server.exception.BadRequestException;
import com.server.exception.ConflictException;
import com.server.exception.ResourceNotFoundException;
import com.server.model.ActivityAction;
import com.server.model.Bill;
import com.server.model.Customer;
import com.server.model.WhatsAppConnection;
import com.server.model.WhatsAppMessage;
import com.server.repository.BillRepository;
import com.server.repository.WhatsAppConnectionRepository;
import com.server.repository.WhatsAppEventRepository;
import com.server.repository.WhatsAppMessageRepository;
import com.server.whatsapp.WhatsAppErrors;
import com.server.whatsapp.WhatsAppException;
import com.server.whatsapp.WhatsAppGateway;
import com.server.whatsapp.WhatsAppSettings;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Sends bills on WhatsApp from the firm's own number (Meta's Cloud API).
 * <ul>
 *   <li><b>When:</b> a bill is saved ({@link #billSaved}, called after the save has committed, on
 *       this class's own threads, so WhatsApp never slows or fails a bill), when its customer
 *       messages the firm ({@link #customerMessaged}: "Send my bills" from the firm's QR code), or by hand
 *       ({@link #sendNow}). Automatically when the firm's number is connected with "Send bills on
 *       WhatsApp automatically" on, the firm is open (not Plan Expired), the bill is active and its
 *       customer has a 10-digit mobile and hasn't replied STOP. Nobody is asked first (no opt-in,
 *       owner 30 Oct 2026). Never twice automatically for one bill.</li>
 *   <li><b>How:</b> the bill's PDF is uploaded to the number, then sent as a document (free-form)
 *       when the customer messaged the number in the last 24 hours, else with the approved bill
 *       template (a document header and the customer, bill number, shop, total and due). If Meta
 *       says the window has closed (131047), it goes with the template at once.</li>
 *   <li><b>When Meta refuses:</b> busy or silent Meta is tried again (30 s, 2 min, 10 min; the
 *       per-customer limit 4^n s); anything else fails with a plain reason, and the bill panel offers
 *       the old ways (the trader's own WhatsApp, or print). An account-level refusal (payment,
 *       quality, a revoked token: Meta's own codes only) pauses the firm's sending, and a broken
 *       connection asks the owner to reconnect. A message whose answer was lost after it reached
 *       Meta is never sent again on its own: its status webhook (which names it, see
 *       {@link #reference}) settles it, or after 10 minutes it fails with "check the customer's chat".</li>
 *   <li><b>The queue</b> is the database's QUEUED rows: every few seconds (and when a send ends)
 *       the due ones go to {@link #SENDERS} threads, firms taking turns, at most {@link #PER_FIRM} of
 *       one firm's at a time, so a busy firm or a slow Meta never holds up everyone's bills. A firm
 *       has at most {@link #MAX_BACKLOG} waiting.</li>
 * </ul>
 * Every send and every failure is in the bill's history.
 */
@Slf4j
@Service
public class WhatsAppSender {

    /** "Send my bills": the customer's unsent bills of the last 7 days, at most 3, newest first. */
    static final Duration REPLY_LOOKBACK = Duration.ofDays(7);
    static final int REPLY_MAX_BILLS = 3;
    /**
     * Meta allows one message every 6 seconds to the same person. Queued sends are picked up to
     * {@link #PUMP_EVERY} late, so their due times are this far apart.
     */
    static final Duration SAME_CUSTOMER_GAP = Duration.ofSeconds(12);
    /** The line every message ends with. */
    static final String STOP_LINE = "Reply STOP to stop bills on WhatsApp.";
    public static final String AUTO_ACTOR = "Munim (automatic)";
    /** Threads calling Meta, and how many of them one firm's sends may hold at once. */
    static final int SENDERS = 4;
    static final int PER_FIRM = 2;
    /** Sends one firm may have waiting; past it a saved bill isn't queued (it can still be sent from its panel). */
    static final int MAX_BACKLOG = 500;
    /** Saved bills and customers' messages waiting to be looked at; past it they're dropped, and logged. */
    static final int INTAKE_MAX = 2000;
    /** How often the queue is looked at (and at once whenever a send ends). */
    static final Duration PUMP_EVERY = Duration.ofSeconds(5);
    /**
     * Sending by hand (the bill's panel), in any 24 hours: at most this many times a bill, and a
     * firm, so a loop over the bill list can't spend the firm's Meta limit or spam its customers.
     */
    static final int MANUAL_PER_BILL = 5;
    static final int MANUAL_PER_FIRM = 300;
    /** Handled webhook updates are kept this long (Meta sends one again for up to 7 days). */
    static final Duration EVENTS_KEPT = Duration.ofDays(10);

    private final WhatsAppSettings settings;
    private final WhatsAppGateway gateway;
    private final WhatsAppAccounts accounts;
    private final WhatsAppConnectionRepository connections;
    private final WhatsAppMessageRepository messages;
    private final WhatsAppEventRepository events;
    private final BillRepository billRepository;
    private final BillPdfService pdfService;
    private final ActivityService activity;
    private final AdvisoryLocks advisoryLocks;
    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;
    /** Database work only (a saved bill's row, "Send my bills"): one thread, at most {@link #INTAKE_MAX} waiting. */
    private final ThreadPoolExecutor intake;
    /** Meta's calls: a bill's send (handed out only to a free thread) and the STOP reply. */
    private final ThreadPoolExecutor senders;
    /** Looks at the queue and runs the sweeps. */
    private final ScheduledExecutorService clock;
    /** Sends handed to {@link #senders} and not finished: message id → firm. */
    private final Map<Long, Long> inFlight = new ConcurrentHashMap<>();
    private final AtomicBoolean pumpAsked = new AtomicBoolean();

    public WhatsAppSender(WhatsAppSettings settings, WhatsAppGateway gateway, WhatsAppAccounts accounts,
                          WhatsAppConnectionRepository connections, WhatsAppMessageRepository messages,
                          WhatsAppEventRepository events, BillRepository billRepository, BillPdfService pdfService,
                          ActivityService activity, AdvisoryLocks advisoryLocks, JdbcTemplate jdbc, TransactionTemplate tx) {
        this.settings = settings;
        this.gateway = gateway;
        this.accounts = accounts;
        this.connections = connections;
        this.messages = messages;
        this.events = events;
        this.billRepository = billRepository;
        this.pdfService = pdfService;
        this.activity = activity;
        this.advisoryLocks = advisoryLocks;
        this.jdbc = jdbc;
        this.tx = tx;
        this.intake = new ThreadPoolExecutor(1, 1, 0, TimeUnit.MILLISECONDS, new ArrayBlockingQueue<>(INTAKE_MAX), threads("whatsapp-intake"));
        this.senders = new ThreadPoolExecutor(SENDERS, SENDERS, 0, TimeUnit.MILLISECONDS, new ArrayBlockingQueue<>(SENDERS * 4),
                threads("whatsapp-send"));
        this.clock = Executors.newSingleThreadScheduledExecutor(threads("whatsapp-clock"));
    }

    private static ThreadFactory threads(String name) {
        AtomicInteger n = new AtomicInteger();
        return r -> {
            Thread t = new Thread(r, name + "-" + n.incrementAndGet());
            t.setDaemon(true);
            return t;
        };
    }

    @PreDestroy
    void stop() {
        clock.shutdownNow();
        intake.shutdownNow();
        senders.shutdownNow();
    }

    /** The queue every few seconds; every minute, sends left half-done; daily, old webhook updates. */
    @EventListener(ApplicationReadyEvent.class)
    public void startSweeper() {
        if (!settings.enabled()) return;
        clock.scheduleWithFixedDelay(() -> safely("queue", this::pump), PUMP_EVERY.toMillis(), PUMP_EVERY.toMillis(), TimeUnit.MILLISECONDS);
        clock.scheduleWithFixedDelay(() -> safely("sweep", this::sweep), 60, 60, TimeUnit.SECONDS);
        clock.scheduleWithFixedDelay(() -> safely("old updates", this::purgeEvents), 10, 24 * 60, TimeUnit.MINUTES);
    }

    /** Marks failed the sends left half-done, then sends the queued messages that are due now. */
    public void sendDue() {
        sweep();
        pump();
    }

    /** Sends left SENDING for 10 minutes (a stop mid-send, or Meta's answer lost) are failed, never sent again. */
    private void sweep() {
        Integer stuck = tx.execute(s -> messages.failStuck(Instant.now().minus(Duration.ofMinutes(10))));
        if (stuck != null && stuck > 0) log.warn("[WhatsApp] {} send(s) WhatsApp never confirmed were marked failed", stuck);
    }

    private void purgeEvents() {
        Instant before = Instant.now().minus(EVENTS_KEPT);
        Integer gone;
        do {
            gone = tx.execute(s -> events.purge(before));
        } while (gone != null && gone > 0);
    }

    /**
     * Hands the due queued sends to free sender threads: firms take turns, and one firm's sends hold
     * at most {@link #PER_FIRM} threads. The rest wait in the database, never in memory.
     */
    void pump() {
        int free = SENDERS - inFlight.size();
        if (free <= 0) return;
        for (Object[] row : messages.findDueInTurn(Instant.now(), PER_FIRM, SENDERS * PER_FIRM * 2)) {
            if (free <= 0) return;
            Long id = ((Number) row[0]).longValue();
            Long shopId = ((Number) row[1]).longValue();
            if (inFlight.containsKey(id) || inFlight.values().stream().filter(shopId::equals).count() >= PER_FIRM) continue;
            inFlight.put(id, shopId);
            try {
                senders.execute(() -> {
                    try {
                        safely("message #" + id, () -> deliver(id));
                    } finally {
                        inFlight.remove(id);
                        kick();
                    }
                });
                free--;
            } catch (RejectedExecutionException e) {
                inFlight.remove(id);
                return;
            }
        }
    }

    /** Looks at the queue soon (once, however often it's asked meanwhile). */
    private void kick() {
        if (!pumpAsked.compareAndSet(false, true)) return;
        try {
            clock.execute(() -> {
                pumpAsked.set(false);
                safely("queue", this::pump);
            });
        } catch (RejectedExecutionException e) {
            pumpAsked.set(false);
        }
    }

    // ───────────────────────────────────────────────────────────── triggers ──

    /** A bill was saved (its transaction has committed): send it if everything allows. Never throws, never waits. */
    public void billSaved(Long shopId, Long billId) {
        if (!settings.enabled() || shopId == null || billId == null) return;
        run(intake, "bill " + billId, () -> queueAuto(shopId, billId, WhatsAppMessage.Trigger.SAVE, Duration.ZERO));
    }

    /** These customers just messaged the firm's number: send their recent bills that never went out ("Send my bills"). */
    public void customerMessaged(Long shopId, List<Long> customerIds) {
        if (!settings.enabled() || customerIds.isEmpty()) return;
        run(intake, "customers " + customerIds, () -> {
            Instant since = Instant.now().minus(REPLY_LOOKBACK);
            for (Long customerId : customerIds) {
                List<Long> bills = messages.findUnsentBills(shopId, customerId, since, REPLY_MAX_BILLS);
                for (int i = 0; i < bills.size(); i++) {
                    // Oldest first, a few seconds apart (Meta's limit per customer).
                    queueAuto(shopId, bills.get(i), WhatsAppMessage.Trigger.REPLY, SAME_CUSTOMER_GAP.multipliedBy(bills.size() - 1 - i));
                }
            }
        });
    }

    /**
     * A customer sent STOP: one short reply from the firm's number says it's done and how to undo it
     * (free-form: their message just opened the window). Best effort; nothing is stored.
     */
    public void confirmStop(Long shopId, String waId) {
        if (!settings.enabled() || waId == null) return;
        run(senders, "stop reply", () -> {
            WhatsAppConnection conn = accounts.connected(shopId).orElse(null);
            String token = conn != null ? accounts.token(conn) : null;
            if (token == null || !accounts.firmOpen(shopId)) return;
            List<String> names = jdbc.queryForList("SELECT name FROM shops WHERE id = ?", String.class, shopId);
            String shop = names.isEmpty() ? null : names.get(0);
            try {
                gateway.sendText(token, conn.getPhoneNumberId(), "+" + waId,
                        "You won't get bills from " + (shop != null ? shop : "us") + " on WhatsApp any more. Reply START to get them again.");
            } catch (WhatsAppException e) {
                log.info("[WhatsApp] the STOP reply wasn't sent ({})", e.getMessage());
            }
        });
    }

    /**
     * Queues an automatic send (due after {@code wait}) when the firm, the bill and its customer
     * allow it; the queue sends it. The row is claimed in the database (uk_whatsapp_messages_auto),
     * so two triggers at once, or a retried save, send it once.
     */
    void queueAuto(Long shopId, Long billId, WhatsAppMessage.Trigger trigger, Duration wait) {
        Long id = tx.execute(s -> {
            WhatsAppConnection conn = accounts.connected(shopId).orElse(null);
            if (conn == null || !Boolean.TRUE.equals(conn.getAutoSend()) || !accounts.firmOpen(shopId)) return null;
            Bill bill = billRepository.findByIdAndShopId(billId, shopId).orElse(null);
            if (bill == null || bill.getStatus() != Bill.BillStatus.ACTIVE) return null;
            Customer customer = bill.getCustomer();
            if (customer == null || accounts.stopped(shopId, customer)) return null;
            String to = WhatsAppAccounts.e164(customer.getPhone());
            if (to == null) return null;
            if (messages.countQueued(shopId) >= MAX_BACKLOG) {
                log.warn("[WhatsApp] firm #{} has {} sends waiting: bill #{} isn't queued", shopId, MAX_BACKLOG, billId);
                return null;
            }
            long seconds = wait.toSeconds();
            List<Long> ids = jdbc.queryForList("""
                    INSERT INTO whatsapp_messages (shop_id, bill_id, customer_id, phone_number_id, to_number, auto, trigger_kind,
                                                   status, attempts, next_attempt_at, created_at, updated_at)
                    VALUES (?, ?, ?, ?, ?, true, ?, 'QUEUED', 0, CASE WHEN ? > 0 THEN now() + ? * interval '1 second' END, now(), now())
                    ON CONFLICT (bill_id) WHERE auto AND status <> 'FAILED' DO NOTHING
                    RETURNING id
                    """, Long.class, shopId, billId, customer.getId(), conn.getPhoneNumberId(), to, trigger.name(), seconds, seconds);
            return ids.isEmpty() ? null : ids.get(0);
        });
        if (id != null) kick();
    }

    /**
     * Sends (or sends again) a bill by hand, from the bill's panel: at once, while the person waits.
     * Refused in plain words when it can't go from the firm's number; the panel then offers the
     * trader's own WhatsApp. Not while a send of the bill is waiting or on its way (a retry
     * included), and at most {@link #MANUAL_PER_BILL} times a bill and {@link #MANUAL_PER_FIRM} a
     * firm in 24 hours. The bill panel reads the bill's sends afresh afterwards.
     * <p>
     * Checked, saved and made ready to go in one transaction: the send goes with the bill and number
     * just read and checked (a queued send reads them again when it goes).
     */
    public void sendNow(Long shopId, Long billId, ActivityService.Actor actor) {
        Prepared[] prepared = new Prepared[1];
        RuntimeException[] notReady = new RuntimeException[1];
        Long id = tx.execute(s -> {
            Bill bill = billRepository.findByIdAndShopId(billId, shopId)
                    .orElseThrow(() -> new ResourceNotFoundException("Bill not found"));
            if (!settings.enabled()) throw new BadRequestException("Sending from your own WhatsApp number isn't set up on Munim yet.");
            WhatsAppConnection conn = accounts.current(shopId).orElse(null);
            if (conn == null) {
                throw new BadRequestException("Connect the firm's WhatsApp number first (the Owner, in Settings → WhatsApp). "
                        + "For now, send it from your own WhatsApp.");
            }
            String refused = cannotSend(conn, bill);
            if (refused != null) throw new BadRequestException(refused);
            // Two presses at once take turns, so the checks below see each other's row.
            advisoryLocks.lock("whatsapp-bill:" + billId);
            List<WhatsAppMessage> earlier = messages.findByBillIdAndShopIdOrderByCreatedAtDescIdDesc(billId, shopId);
            if (earlier.stream().anyMatch(m -> m.getStatus() == WhatsAppMessage.Status.SENDING || m.getStatus() == WhatsAppMessage.Status.QUEUED)) {
                throw new ConflictException("This bill is being sent on WhatsApp right now.");
            }
            Instant day = Instant.now().minus(Duration.ofDays(1));
            if (messages.countManualForBill(billId, shopId, day) >= MANUAL_PER_BILL) {
                throw new ConflictException("This bill was sent on WhatsApp by hand " + MANUAL_PER_BILL + " times in the last 24 hours. "
                        + "If the customer still needs it, send it from your own WhatsApp.");
            }
            if (messages.countManualForFirm(shopId, day) >= MANUAL_PER_FIRM) {
                throw new ConflictException("The firm has sent " + MANUAL_PER_FIRM + " bills on WhatsApp by hand in the last 24 hours, "
                        + "the most Munim allows. Send more from your own WhatsApp, or let bills go automatically (Settings → WhatsApp).");
            }
            Customer customer = bill.getCustomer();
            // Saved as being sent by this request (attempt 1), so the queue never takes it meanwhile.
            WhatsAppMessage m = messages.save(WhatsAppMessage.builder()
                    .shopId(shopId).billId(billId).customerId(customer.getId())
                    .phoneNumberId(conn.getPhoneNumberId())
                    .toNumber(WhatsAppAccounts.e164(customer.getPhone()))
                    .auto(false).trigger(WhatsAppMessage.Trigger.MANUAL)
                    .status(WhatsAppMessage.Status.SENDING).attempts(1)
                    .requestedBy(actor.userId()).requestedByName(cut(actor.name(), 150)).requestedByRole(actor.role())
                    .build());
            // cannotSend passed, so the number is connected and usable, as prepare(id) would find it.
            try {
                prepared[0] = ready(m, bill, conn, actorOf(m), BillService.line(bill));
            } catch (RuntimeException e) {
                notReady[0] = e;
            }
            return m.getId();
        });
        if (notReady[0] != null) pdfFailed(id, notReady[0]);
        else send(id, prepared[0]);
    }

    /** Why this bill can't go from the firm's number now (by hand), in plain words; null when it can. */
    public String cannotSend(WhatsAppConnection conn, Bill bill) {
        if (conn.getStatus() == WhatsAppConnection.Status.NEEDS_RECONNECT) {
            return conn.getProblem() != null ? conn.getProblem() : "The firm's WhatsApp number needs to be reconnected (Settings → WhatsApp).";
        }
        if (!accounts.usable(conn)) {
            return conn.getMode() == WhatsAppConnection.Mode.TEST
                    ? "Meta's test number isn't set up on Munim any more. Send it from your own WhatsApp."
                    : "Sending from your own WhatsApp number isn't set up on Munim right now. Send it from your own WhatsApp.";
        }
        if (!accounts.firmOpen(bill.getShop().getId())) return "This firm's plan has expired: nothing is sent until it's renewed.";
        if (bill.getStatus() != Bill.BillStatus.ACTIVE) return "This bill is cancelled, so it isn't sent from the firm's number.";
        Customer customer = bill.getCustomer();
        if (customer == null) return "This bill has no customer. Send it from your own WhatsApp.";
        if (WhatsAppAccounts.e164(customer.getPhone()) == null) {
            return customer.getName() + " has no 10-digit mobile number. Add it on the customer, or send from your own WhatsApp.";
        }
        // Their opt-out (theirs, or their number's) stands (Meta's WhatsApp Business Messaging Policy) until they reply START.
        if (accounts.stopped(bill.getShop().getId(), customer)) {
            return customer.getName() + " replied STOP: no bills go to them from your number until they reply START. "
                    + "Send it from your own WhatsApp, or print it.";
        }
        if (paused(conn, false) && paused(conn, true)) return conn.getPausedReason();
        return null;
    }

    // ────────────────────────────────────────────────────────────── sending ──

    /** What a send needs, read inside a transaction; {@code refused} when it can't go. */
    private record Prepared(String token, String phoneNumberId, String to, byte[] pdf, String fileName, String caption,
                            WhatsAppMessage.Kind kind, boolean templateReady, String template, String language,
                            List<String> values, String line, ActivityService.Actor actor, String refused, Integer refusedCode) {}

    /**
     * Sends one queued message. Never inside a transaction: Meta's calls don't hold a database
     * connection. Only one caller sends a given row ({@code take}).
     */
    void deliver(Long messageId) {
        Integer taken = tx.execute(s -> messages.take(messageId, Instant.now()));
        if (taken == null || taken == 0) return;
        send(messageId);
    }

    /** Sends a message this caller holds (SENDING), reading what it needs first. */
    private void send(Long messageId) {
        Prepared p;
        try {
            p = tx.execute(s -> prepare(messageId));
        } catch (RuntimeException e) {
            pdfFailed(messageId, e);
            return;
        }
        if (p == null) return;
        send(messageId, p);
    }

    private void pdfFailed(Long messageId, RuntimeException e) {
        log.warn("[WhatsApp] message #{} couldn't be prepared: {}", messageId, e.toString());
        finishFailed(messageId, null, "Munim couldn't make the bill's PDF. Send it from your own WhatsApp.", e.toString(), null, null);
    }

    /** Sends a message this caller holds (SENDING), with what it needs read already. */
    private void send(Long messageId, Prepared p) {
        if (p.refused() != null) {
            finishFailed(messageId, p.refusedCode(), p.refused(), null, p, null);
            return;
        }
        WhatsAppMessage.Kind kind = p.kind();
        String reference = reference(messageId);
        String mediaId;
        try {
            // Uploading the PDF sends nothing to the customer: any failure can be tried again.
            mediaId = gateway.uploadMedia(p.token(), p.phoneNumberId(), p.pdf(), "application/pdf", p.fileName());
        } catch (RuntimeException e) {
            refused(messageId, kind, unexpected(messageId, e), p);
            return;
        }
        WhatsAppGateway.Sent sent;
        try {
            try {
                sent = kind == WhatsAppMessage.Kind.DOCUMENT
                        ? gateway.sendDocument(p.token(), p.phoneNumberId(), p.to(), mediaId, p.fileName(), p.caption(), reference)
                        : gateway.sendTemplate(p.token(), p.phoneNumberId(), p.to(), p.template(), p.language(), mediaId, p.fileName(),
                        p.values(), reference);
            } catch (WhatsAppException e) {
                // The window had closed after all: the bill template, at once.
                if (WhatsAppErrors.next(e.code()) != WhatsAppErrors.Next.USE_TEMPLATE || kind != WhatsAppMessage.Kind.DOCUMENT) throw e;
                if (!p.templateReady()) throw new WhatsAppException(132001, 0, "The bill template isn't approved yet", null);
                kind = WhatsAppMessage.Kind.TEMPLATE;
                sent = gateway.sendTemplate(p.token(), p.phoneNumberId(), p.to(), p.template(), p.language(), mediaId, p.fileName(),
                        p.values(), reference);
            }
        } catch (RuntimeException e) {
            WhatsAppException w = unexpected(messageId, e);
            // Meta may have sent it: never again on its own (the customer would get it twice).
            if (w.uncertain()) unconfirmed(messageId, kind, w);
            else refused(messageId, kind, w, p);
            return;
        }
        // Meta has it now: never sent again, whatever happens next. A row that can't be saved stays
        // SENDING, and the sweep marks it with "check the customer's chat" after 10 minutes.
        try {
            finishSent(messageId, kind, sent, p);
        } catch (RuntimeException e) {
            log.error("[WhatsApp] message #{} went to Meta ({}) but couldn't be saved: {}", messageId, sent.messageId(), e.toString());
        }
    }

    /** Who a send is by: the person who pressed Send, else Munim itself. */
    private static ActivityService.Actor actorOf(WhatsAppMessage m) {
        return m.isAuto() || m.getRequestedByName() == null
                ? new ActivityService.Actor(null, AUTO_ACTOR, null)
                : new ActivityService.Actor(m.getRequestedBy(), m.getRequestedByName(), m.getRequestedByRole());
    }

    private Prepared prepare(Long messageId) {
        WhatsAppMessage m = messages.findById(messageId).orElse(null);
        if (m == null) return null;
        ActivityService.Actor actor = actorOf(m);
        Bill bill = billRepository.findByIdAndShopId(m.getBillId(), m.getShopId()).orElse(null);
        if (bill == null) return refusal("The bill was deleted before it went.", null, actor, null);
        String line = BillService.line(bill);
        // Given to another customer since this was queued: it never goes to the old one's number.
        if (m.getCustomerId() != null && (bill.getCustomer() == null || !m.getCustomerId().equals(bill.getCustomer().getId()))) {
            return refusal("The bill was given to another customer before it went. Send it again to send it to them.",
                    null, actor, line);
        }
        // The customer's number was changed since this was queued: it never goes to the old number.
        if (m.getToNumber() != null && bill.getCustomer() != null
                && !m.getToNumber().equals(WhatsAppAccounts.e164(bill.getCustomer().getPhone()))) {
            return refusal("The customer's number was changed before it went. Send it again to send it to the new number.",
                    null, actor, line);
        }
        WhatsAppConnection conn = accounts.connected(m.getShopId()).orElse(null);
        if (conn == null) {
            WhatsAppConnection any = accounts.current(m.getShopId()).orElse(null);
            return refusal(any != null && any.getProblem() != null ? any.getProblem()
                    : "The firm's WhatsApp number isn't connected now.", null, actor, line);
        }
        String refused = cannotSend(conn, bill);
        if (refused != null) return refusal(refused, null, actor, line);
        return ready(m, bill, conn, actor, line);
    }

    /** The rest of a send's preparation, once the bill can go from the firm's connected number: the token, the kind, the PDF. */
    private Prepared ready(WhatsAppMessage m, Bill bill, WhatsAppConnection conn, ActivityService.Actor actor, String line) {
        String token = accounts.token(conn);
        if (token == null) return refusal(WhatsAppErrors.plain(190), 190, actor, line);

        Customer customer = bill.getCustomer();
        // A send already found outside the window (Meta's 131047) goes with the template whatever Munim's clock says.
        boolean window = m.getKind() != WhatsAppMessage.Kind.TEMPLATE && accounts.windowOpen(conn, customer);
        boolean templateReady = WhatsAppTemplates.sendable(conn.getTemplateStatus()) && conn.getTemplateName() != null;
        WhatsAppMessage.Kind kind = window ? WhatsAppMessage.Kind.DOCUMENT : WhatsAppMessage.Kind.TEMPLATE;
        if (kind == WhatsAppMessage.Kind.TEMPLATE) {
            if (!templateReady) return refusal(templateNotReady(conn), 132001, actor, line);
            if (paused(conn, true)) return refusal(conn.getPausedReason(), null, actor, line);
        } else if (paused(conn, false)) {
            return refusal(conn.getPausedReason(), null, actor, line);
        }

        byte[] pdf = pdfService.render(bill);
        // A blank or broken file must never go out as the bill.
        if (pdf == null || pdf.length < 800 || pdf[0] != '%' || pdf[1] != 'P') {
            return refusal("Munim couldn't make the bill's PDF. Send it from your own WhatsApp.", null, actor, line);
        }
        String shop = bill.getShop().getName();
        BigDecimal due = bill.getDueAmount() != null ? bill.getDueAmount() : BigDecimal.ZERO;
        List<String> values = List.of(
                value(customer.getName()), value(bill.getBillNumber()), value(shop),
                value(BillPdfService.money(bill.getTotalAmount())), value(BillPdfService.money(due)));
        String caption = WhatsAppService.message(bill) + "\n" + STOP_LINE;
        return new Prepared(token, conn.getPhoneNumberId(), m.getToNumber() != null ? m.getToNumber() : WhatsAppAccounts.e164(customer.getPhone()),
                pdf, BillPdfService.fileName(bill), caption, kind, templateReady, conn.getTemplateName(),
                conn.getTemplateLanguage() != null ? conn.getTemplateLanguage() : WhatsAppTemplates.LANGUAGE,
                values, line, actor, null, null);
    }

    private static Prepared refusal(String reason, Integer code, ActivityService.Actor actor, String line) {
        return new Prepared(null, null, null, null, null, null, null, false, null, null, null, line, actor, reason, code);
    }

    static String templateNotReady(WhatsAppConnection conn) {
        String status = conn.getTemplateStatus();
        if (status == null || "NOT_CREATED".equals(status)) {
            return "The customer hasn't messaged you in the last 24 hours, and the bill template isn't made yet. "
                    + "The Owner can make it in Settings → WhatsApp. Send this one from your own WhatsApp.";
        }
        if ("REJECTED".equalsIgnoreCase(status)) {
            return "The customer hasn't messaged you in the last 24 hours, and Meta rejected the bill template. "
                    + "Send this one from your own WhatsApp.";
        }
        if ("PAUSED".equalsIgnoreCase(status)) return WhatsAppErrors.plain(132015);
        if ("DISABLED".equalsIgnoreCase(status)) return WhatsAppErrors.plain(132016);
        if ("PENDING".equalsIgnoreCase(status) || "IN_APPEAL".equalsIgnoreCase(status)) {
            return "The customer hasn't messaged you in the last 24 hours, and the bill template is still waiting for Meta's "
                    + "approval (usually minutes, at most 24 hours). Send this one from your own WhatsApp.";
        }
        return "The customer hasn't messaged you in the last 24 hours, and Meta doesn't allow the bill template now ("
                + WhatsAppConnectService.templateWords(status) + "). Send this one from your own WhatsApp.";
    }

    /** Whether sending is paused for the firm now: for the bill template ({@code template}) or for PDFs in the chat. */
    static boolean paused(WhatsAppConnection conn, boolean template) {
        if (conn.getPausedUntil() == null || !conn.getPausedUntil().isAfter(Instant.now())) return false;
        return template || !Boolean.TRUE.equals(conn.getPausedTemplatesOnly());
    }

    private void finishSent(Long messageId, WhatsAppMessage.Kind kind, WhatsAppGateway.Sent sent, Prepared p) {
        tx.executeWithoutResult(s -> {
            WhatsAppMessage m = messages.findById(messageId).orElseThrow();
            m.setKind(kind);
            m.setWaMessageId(sent.messageId());
            // A status webhook may already have moved it on (it can beat this answer back).
            if (m.getStatus().rank() == 0) m.setStatus(WhatsAppMessage.Status.SENT);
            if (m.getSentAt() == null) m.setSentAt(Instant.now());
            m.setErrorCode(null);
            m.setErrorText(null);
            m.setNextAttemptAt(null);
            messages.save(m);
            activity.recordAs(p.actor(), m.getShopId(), ActivityAction.BILL_WHATSAPP_SENT, "BILL", m.getBillId(),
                    p.line() + " · to " + WhatsAppAccounts.pretty(p.to()) + " · "
                            + (kind == WhatsAppMessage.Kind.DOCUMENT ? "the PDF in their chat" : "with the bill template"), List.of());
        });
        log.info("[WhatsApp] bill #{} sent ({}, message #{})", p.line() != null ? p.line().split(" · ")[0] : "?", kind, messageId);
    }

    /**
     * Meta refused: try again later (the queue picks it up when due), or fail with a plain reason
     * (and pause the firm when the account is the problem).
     */
    private void refused(Long messageId, WhatsAppMessage.Kind kind, WhatsAppException e, Prepared p) {
        int code = e.code();
        String plain = WhatsAppErrors.plain(e);
        WhatsAppMessage current = messages.findById(messageId).orElse(null);
        int attempts = current != null ? current.getAttempts() : WhatsAppErrors.MAX_ATTEMPTS;
        boolean retry = WhatsAppErrors.next(code) == WhatsAppErrors.Next.RETRY;
        if (retry && attempts < WhatsAppErrors.MAX_ATTEMPTS) {
            Duration wait = WhatsAppErrors.retryDelay(code, attempts);
            tx.executeWithoutResult(s -> {
                WhatsAppMessage m = messages.findById(messageId).orElseThrow();
                m.setKind(kind);
                m.setStatus(WhatsAppMessage.Status.QUEUED);
                m.setErrorCode(code);
                m.setErrorText(plain);
                m.setErrorDetail(cut(detail(e), 400));
                m.setNextAttemptAt(Instant.now().plus(wait));
                messages.save(m);
            });
            return;
        }
        String last = retry ? "WhatsApp didn't take the bill after " + attempts + " tries. Send it again later, or from your own WhatsApp." : plain;
        finishFailed(messageId, code, last, detail(e), p, kind);
        pauseIfNeeded(p != null ? p.phoneNumberId() : null, current != null ? current.getShopId() : null, code, plain);
    }

    /**
     * The message reached Meta but its answer was lost (no answer, an unreadable one, or one without
     * the message id), so it may have gone. Never sent again on its own: it stays SENDING until its
     * status webhook names it ({@link #reference}), else the sweep fails it after 10 minutes with
     * "check the customer's chat". Nothing is paused.
     */
    private void unconfirmed(Long messageId, WhatsAppMessage.Kind kind, WhatsAppException e) {
        log.warn("[WhatsApp] message #{} went to Meta but its answer was lost ({}): waiting for its status", messageId, e.getMessage());
        tx.executeWithoutResult(s -> messages.findById(messageId).ifPresent(m -> {
            m.setKind(kind);
            m.setErrorCode(WhatsAppException.NO_ANSWER);
            m.setErrorDetail(cut(detail(e), 400));
            messages.save(m);
        }));
    }

    /**
     * Meta said later, in a status webhook, that a PDF sent in the chat failed because the 24-hour
     * window had closed (131047): it goes again at once with the bill template, as a new send (the
     * failed one stays in the bill's history). Once only: the new send is a template.
     */
    public void windowClosed(Long failedMessageId) {
        if (!settings.enabled()) return;
        run(intake, "template after 131047", () -> {
            Long id = tx.execute(s -> {
                WhatsAppMessage failed = messages.findById(failedMessageId).orElse(null);
                if (failed == null || failed.getStatus() != WhatsAppMessage.Status.FAILED || failed.getKind() != WhatsAppMessage.Kind.DOCUMENT) {
                    return null;
                }
                if (failed.isAuto()) {
                    List<Long> ids = jdbc.queryForList("""
                            INSERT INTO whatsapp_messages (shop_id, bill_id, customer_id, phone_number_id, to_number, auto, trigger_kind,
                                                           kind, status, attempts, created_at, updated_at)
                            VALUES (?, ?, ?, ?, ?, true, ?, 'TEMPLATE', 'QUEUED', 0, now(), now())
                            ON CONFLICT (bill_id) WHERE auto AND status <> 'FAILED' DO NOTHING
                            RETURNING id
                            """, Long.class, failed.getShopId(), failed.getBillId(), failed.getCustomerId(), failed.getPhoneNumberId(),
                            failed.getToNumber(), failed.getTrigger().name());
                    return ids.isEmpty() ? null : ids.get(0);
                }
                return messages.save(WhatsAppMessage.builder()
                        .shopId(failed.getShopId()).billId(failed.getBillId()).customerId(failed.getCustomerId())
                        .phoneNumberId(failed.getPhoneNumberId()).toNumber(failed.getToNumber())
                        .auto(false).trigger(failed.getTrigger()).kind(WhatsAppMessage.Kind.TEMPLATE)
                        .status(WhatsAppMessage.Status.QUEUED)
                        .requestedBy(failed.getRequestedBy()).requestedByName(failed.getRequestedByName())
                        .requestedByRole(failed.getRequestedByRole())
                        .build()).getId();
            });
            if (id != null) kick();
        });
    }

    private void finishFailed(Long messageId, Integer code, String plain, String detail, Prepared p, WhatsAppMessage.Kind kind) {
        tx.executeWithoutResult(s -> {
            WhatsAppMessage m = messages.findById(messageId).orElse(null);
            if (m == null) return;
            if (kind != null) m.setKind(kind);
            m.setStatus(WhatsAppMessage.Status.FAILED);
            m.setErrorCode(code);
            m.setErrorText(cut(plain, 400));
            m.setErrorDetail(cut(detail, 400));
            m.setFailedAt(Instant.now());
            m.setNextAttemptAt(null);
            messages.save(m);
            ActivityService.Actor actor = p != null && p.actor() != null ? p.actor() : new ActivityService.Actor(null, AUTO_ACTOR, null);
            String line = p != null && p.line() != null ? p.line() : "Bill #" + m.getBillId();
            activity.recordAs(actor, m.getShopId(), ActivityAction.BILL_WHATSAPP_FAILED, "BILL", m.getBillId(),
                    cut(line + " · " + plain, 500), List.of());
        });
    }

    /**
     * After an account-level refusal: sending pauses for the firm (only the bill template when the
     * problem is the business-started limit or payment), and a broken connection asks to be reconnected.
     */
    void pauseIfNeeded(String phoneNumberId, Long shopId, int code, String plain) {
        Duration pause = WhatsAppErrors.pauseFor(code);
        if (pause == null || shopId == null) return;
        tx.executeWithoutResult(s -> connections.findByShopId(shopId).ifPresent(c -> {
            if (phoneNumberId != null && !phoneNumberId.equals(c.getPhoneNumberId())) return;
            boolean templatesOnly = code == 131042 || code == 131048 || code == 131064;
            c.setPausedUntil(Instant.now().plus(pause));
            c.setPausedReason(cut(plain, 400));
            c.setPausedTemplatesOnly(templatesOnly);
            if (WhatsAppErrors.needsReconnect(code) && c.getStatus() == WhatsAppConnection.Status.CONNECTED) {
                c.setStatus(WhatsAppConnection.Status.NEEDS_RECONNECT);
                c.setProblem(cut(plain, 400));
                activity.recordAs(new ActivityService.Actor(null, "WhatsApp", null), shopId, ActivityAction.WHATSAPP_STATUS_CHANGED,
                        "SHOP", shopId, cut("Needs reconnecting · " + plain, 500), List.of());
            }
            connections.save(c);
        }));
    }

    // ───────────────────────────────────────────────────────────── helpers ──

    private static final String REFERENCE = "munim-message:";

    /** What a send carries in Meta's biz_opaque_callback_data: its row, so a status names it even when Meta's answer was lost. */
    static String reference(Long messageId) {
        return REFERENCE + messageId;
    }

    /** The row a status's biz_opaque_callback_data names, or null. */
    public static Long referenced(String data) {
        if (data == null || !data.startsWith(REFERENCE)) return null;
        try {
            return Long.valueOf(data.substring(REFERENCE.length()));
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /** Meta's refusal as it is; anything else (Munim's own mistake) logged, and never "may have gone". */
    private static WhatsAppException unexpected(Long messageId, RuntimeException e) {
        if (e instanceof WhatsAppException w) return w;
        log.warn("[WhatsApp] message #{} failed before Meta took it: {}", messageId, e.toString());
        return new WhatsAppException("Unexpected: " + e.getClass().getSimpleName(), e, false);
    }

    private static String detail(WhatsAppException e) {
        String d = e.getMessage() != null ? e.getMessage() : "";
        if (e.details() != null) d = d + " · " + e.details();
        if (e.code() > 0) d = "(" + e.code() + ") " + d;
        return d;
    }

    /** A template value: one line, no tabs, no long runs of spaces (Meta refuses them), at most 60 characters. */
    static String value(String s) {
        String v = s == null || s.isBlank() ? "-" : s.replaceAll("\\s+", " ").trim();
        return v.length() > 60 ? v.substring(0, 59) + "…" : v;
    }

    /** Runs {@code task} on {@code on}; when its queue is full (or the server is stopping), it's dropped and logged. */
    private static void run(ThreadPoolExecutor on, String what, Runnable task) {
        try {
            on.execute(() -> safely(what, task));
        } catch (RejectedExecutionException e) {
            log.warn("[WhatsApp] {} skipped: too much waiting, or the server is stopping", what);
        }
    }

    private static void safely(String what, Runnable task) {
        try {
            task.run();
        } catch (RuntimeException e) {
            log.warn("[WhatsApp] {}: {}", what, e.toString());
        }
    }

    private static String cut(String s, int max) {
        return s == null || s.length() <= max ? s : s.substring(0, max - 1) + "…";
    }
}
