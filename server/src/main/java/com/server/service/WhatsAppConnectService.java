package com.server.service;

import com.server.dto.whatsapp.BillWhatsApp;
import com.server.dto.whatsapp.ConnectRequest;
import com.server.dto.whatsapp.WhatsAppView;
import com.server.exception.BadRequestException;
import com.server.exception.ConflictException;
import com.server.exception.ResourceNotFoundException;
import com.server.model.ActivityAction;
import com.server.model.Bill;
import com.server.model.Shop;
import com.server.model.WhatsAppConnection;
import com.server.model.WhatsAppMessage;
import com.server.repository.BillRepository;
import com.server.repository.ShopRepository;
import com.server.repository.UserRepository;
import com.server.repository.WhatsAppConnectionRepository;
import com.server.repository.WhatsAppMessageRepository;
import com.server.util.BusinessZone;
import com.server.whatsapp.WhatsAppErrors;
import com.server.whatsapp.WhatsAppException;
import com.server.whatsapp.WhatsAppGateway;
import com.server.whatsapp.WhatsAppSettings;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.security.SecureRandom;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Connecting a firm's own WhatsApp number (Settings → WhatsApp, Owner only), Meta's test number,
 * and what a bill's panel shows about WhatsApp.
 * <p>
 * Connecting, after Meta's Embedded Signup popup in the browser: the code is exchanged for the
 * firm's business token at once (it lives 30 seconds), the number the browser names is checked to
 * be in the WhatsApp account as that token reads it, the app is subscribed to the account's
 * webhooks, the number is registered with a 6-digit two-step PIN (the one it had, on a reconnect;
 * not for a number that stays on the WhatsApp Business app: its contacts and history are synced
 * instead), then the bill
 * template is made and the "Send my bills" QR code. The token and PIN are stored encrypted. Each
 * step that fails says which, in plain words; the template and QR code never stop the connection.
 * <p>
 * Meta's calls are made outside any database transaction.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class WhatsAppConnectService {

    /** What customers' message says when they scan the "Send my bills" QR code (Settings → WhatsApp; bills don't print it). */
    public static final String QR_MESSAGE = "Send my bills";
    /** Who has Meta's test number, as an owner of another firm sees it. */
    static final String OTHER_FIRM = "another firm";
    private static final SecureRandom RANDOM = new SecureRandom();

    private final WhatsAppSettings settings;
    private final WhatsAppGateway gateway;
    private final WhatsAppAccounts accounts;
    private final WhatsAppTemplates templates;
    private final WhatsAppSender sender;
    private final WhatsAppConnectionRepository connections;
    private final WhatsAppMessageRepository messages;
    private final ShopRepository shopRepository;
    private final UserRepository userRepository;
    private final BillRepository billRepository;
    private final ActivityService activity;
    private final TransactionTemplate tx;
    /**
     * One firm at a time joins or leaves a WhatsApp account (WABA): its webhooks are shared by every
     * firm on it, so a firm leaving unsubscribes them only when no other firm is on it.
     */
    private final Map<String, Object> accountLocks = new ConcurrentHashMap<>();

    // ─────────────────────────────────────────────────────────── the view ──

    /** Settings → WhatsApp. {@code check}: read the number's and the template's status from Meta first. */
    public WhatsAppView view(Long shopId, boolean check) {
        if (check) check(shopId);
        return tx.execute(s -> build(shopId, true));
    }

    /**
     * The admin console's card: as the owner sees it, without the PIN or the QR code's image (the card
     * never shows it, and it was most of the answer). The firm is checked in the same transaction.
     */
    public WhatsAppView adminView(Long shopId) {
        return tx.execute(s -> {
            if (!shopRepository.existsById(shopId)) throw new ResourceNotFoundException("Firm not found");
            return build(shopId, false);
        });
    }

    private WhatsAppView build(Long shopId, boolean owner) {
        WhatsAppView.Signup signup = settings.liveEnabled()
                ? new WhatsAppView.Signup(settings.appId(), settings.configId(), settings.graphVersion(), settings.solutionId())
                : null;
        WhatsAppConnection c = accounts.current(shopId).orElse(null);
        String testUsedBy = null;
        if (settings.testEnabled()) {
            // An owner learns only that it's taken; the admin console names the firm.
            testUsedBy = connections.findActiveTest().stream().filter(t -> !t.getShopId().equals(shopId)).findFirst()
                    .map(t -> owner ? OTHER_FIRM : shopRepository.findById(t.getShopId()).map(Shop::getName).orElse(OTHER_FIRM))
                    .orElse(null);
        }
        return new WhatsAppView(settings.enabled(), settings.liveEnabled(), settings.testEnabled(), testUsedBy,
                settings.webhookEnabled(), owner ? signup : null, c != null ? connection(c, owner) : null, usage(shopId, c));
    }

    private WhatsAppView.Connection connection(WhatsAppConnection c, boolean owner) {
        String tier = c.getLimitTier();
        boolean live = c.getMode() == WhatsAppConnection.Mode.LIVE;
        String status = c.getStatus() == WhatsAppConnection.Status.CONNECTED && !accounts.usable(c)
                ? "NEEDS_RECONNECT" : c.getStatus().name();
        String problem = c.getProblem();
        if (!accounts.usable(c) && problem == null) {
            problem = live ? "WhatsApp sending isn't set up on Munim's server right now." : "Meta's test number isn't set up on Munim's server any more.";
        }
        boolean paused = c.getPausedUntil() != null && c.getPausedUntil().isAfter(Instant.now());
        return new WhatsAppView.Connection(c.getMode().name(), status, c.getDisplayNumber(), c.getVerifiedName(),
                c.getQualityRating(), c.getNumberStatus(), c.getNameStatus(), limitLabel(tier),
                tier != null && !tier.equals("TIER_250") && !tier.equals("TIER_50"), Boolean.TRUE.equals(c.getCoexistence()),
                c.getTemplateName(), c.getTemplateStatus(), c.getTemplateCategory(), c.getTemplateReason(),
                c.getQrLink(), owner ? dataUrl(c.getQrImage()) : null, Boolean.TRUE.equals(c.getAutoSend()),
                paused ? c.getPausedUntil().toString() : null, paused ? c.getPausedReason() : null, problem,
                c.getConnectedAt() != null ? c.getConnectedAt().toString() : null,
                c.getConnectedBy() != null ? userRepository.findNameById(c.getConnectedBy()).orElse(null) : null,
                owner && live ? settings.decrypt(c.getPinEnc()) : null);
    }

    /** "TIER_250" → "250 customers a day". */
    static String limitLabel(String tier) {
        if (tier == null) return null;
        return switch (tier.toUpperCase(Locale.ROOT)) {
            case "TIER_50" -> "50 customers a day";
            case "TIER_250" -> "250 customers a day";
            case "TIER_1K" -> "1,000 customers a day";
            case "TIER_2K" -> "2,000 customers a day";
            case "TIER_10K" -> "10,000 customers a day";
            case "TIER_100K" -> "1,00,000 customers a day";
            case "TIER_UNLIMITED", "UNLIMITED" -> "No daily limit";
            default -> tier;
        };
    }

    private WhatsAppView.Usage usage(Long shopId, WhatsAppConnection c) {
        Instant since = LocalDate.now(BusinessZone.ZONE).withDayOfMonth(1).atStartOfDay(BusinessZone.ZONE).toInstant();
        long freeForm = 0, template = 0, failed = 0, delivered = 0, charged = 0;
        for (Object[] row : messages.countSince(shopId, since)) {
            String kind = (String) row[0];
            String status = (String) row[1];
            String pricing = (String) row[2];
            long n = ((Number) row[3]).longValue();
            boolean went = !"FAILED".equals(status) && !"QUEUED".equals(status) && !"SENDING".equals(status);
            if ("FAILED".equals(status)) failed += n;
            if (went && "DOCUMENT".equals(kind)) freeForm += n;
            if (went && "TEMPLATE".equals(kind)) template += n;
            if ("DELIVERED".equals(status) || "READ".equals(status)) delivered += n;
            if ("regular".equalsIgnoreCase(pricing)) charged += n;
        }
        long onNumber = c != null && c.getPhoneNumberId() != null ? messages.countFreeFormSince(c.getPhoneNumberId(), since) : 0;
        return new WhatsAppView.Usage(freeForm, template, failed, delivered, charged, onNumber);
    }

    // ────────────────────────────────────────────────────────── connecting ──

    /** The firm's own number, after Embedded Signup. */
    public WhatsAppView connect(Long shopId, Long userId, ConnectRequest req) {
        if (!settings.liveEnabled()) {
            throw new BadRequestException("Connecting your own WhatsApp number isn't set up on Munim yet.");
        }
        WhatsAppConnection existing = connections.findByShopId(shopId).orElse(null);
        if (existing != null && existing.getStatus() == WhatsAppConnection.Status.CONNECTED
                && existing.getMode() == WhatsAppConnection.Mode.LIVE && accounts.usable(existing)) {
            throw new ConflictException("This firm already has a WhatsApp number connected. Disconnect it first.");
        }

        String token = step("1 of 5 (signing in with Meta)", () -> gateway.exchangeCode(req.getCode()),
                "The sign-in code lasts 30 seconds: connect again.");
        String wabaId = blank(req.getWabaId()) ? null : req.getWabaId();
        if (wabaId == null) {
            List<String> granted = step("2 of 5 (finding your WhatsApp account)", () -> gateway.grantedWabaIds(token), null);
            if (granted.isEmpty()) throw new BadRequestException("No WhatsApp account was picked. Connect again and pick one.");
            wabaId = granted.get(0);
        }
        final String waba = wabaId;
        // The ids come from the browser: the number must be one of this account's numbers as the
        // firm's own new token reads them, so nobody can record a number they don't control.
        List<WhatsAppGateway.PhoneNumber> numbers = step("2 of 5 (finding your number)", () -> gateway.phoneNumbers(token, waba), null);
        if (numbers.isEmpty()) {
            throw new BadRequestException("No phone number was added. Connect again and add your shop's number.");
        }
        String asked = blank(req.getPhoneNumberId()) ? null : req.getPhoneNumberId();
        WhatsAppGateway.PhoneNumber number = numbers.stream().filter(n -> asked == null || asked.equals(n.id())).findFirst()
                .orElseThrow(() -> new BadRequestException("That number isn't in the WhatsApp account you picked. Connect again."));
        final String phoneId = number.id();
        connections.findActiveByPhoneNumberId(phoneId).filter(c -> !c.getShopId().equals(shopId)).ifPresent(c -> {
            throw new ConflictException("This WhatsApp number is already connected to another firm in Munim.");
        });

        WhatsAppConnection saved;
        synchronized (accountLock(waba)) {
            step("3 of 5 (getting your WhatsApp messages and statuses)", () -> { gateway.subscribeApp(token, waba); return null; }, null);
            String pin = null;
            if (req.isCoexistence()) {
                // Stays on the WhatsApp Business app: already registered. Meta asks for its contacts and
                // history to be synced once, within 24 hours (Munim doesn't keep them).
                for (String sync : List.of("smb_app_state_sync", "history")) {
                    quietly(() -> { gateway.syncBusinessApp(token, phoneId, sync); return null; });
                }
            } else {
                // Reconnecting the same number: its two-step PIN is the one set on it before (never an empty one).
                String kept = existing != null && phoneId.equals(existing.getPhoneNumberId()) ? settings.decrypt(existing.getPinEnc()) : null;
                pin = !blank(req.getPin()) ? req.getPin() : kept != null ? kept : String.format("%06d", RANDOM.nextInt(1_000_000));
                final String p = pin;
                step("4 of 5 (registering the number)", () -> { gateway.register(token, phoneId, p); return null; }, null);
            }

            final String pinFinal = pin;
            saved = tx.execute(s -> {
                WhatsAppConnection c = connections.findByShopId(shopId).orElseGet(() -> WhatsAppConnection.builder().shopId(shopId).build());
                reset(c);
                c.setMode(WhatsAppConnection.Mode.LIVE);
                c.setStatus(WhatsAppConnection.Status.CONNECTED);
                c.setWabaId(waba);
                c.setPhoneNumberId(phoneId);
                c.setBusinessId(blank(req.getBusinessId()) ? null : req.getBusinessId());
                applyNumber(c, number);
                c.setCoexistence(req.isCoexistence());
                c.setTokenEnc(settings.encrypt(token));
                c.setPinEnc(pinFinal != null ? settings.encrypt(pinFinal) : null);
                c.setConnectedAt(Instant.now());
                c.setConnectedBy(userId);
                c.setCheckedAt(Instant.now());
                return connections.save(c);
            });
        }
        finishSetup(saved.getShopId(), token);
        tx.executeWithoutResult(s -> activity.record(shopId, ActivityAction.WHATSAPP_CONNECTED, "SHOP", shopId,
                cut(describe(saved) + (req.isCoexistence() ? " · stays on the WhatsApp Business app" : ""), 500)));
        log.info("[WhatsApp] firm #{} connected its number ({}{})", shopId, saved.getDisplayNumber(), req.isCoexistence() ? ", coexistence" : "");
        return view(shopId, false);
    }

    /** Meta's test number for this firm (Settings), when no other firm uses it. */
    public WhatsAppView connectTest(Long shopId) {
        if (!settings.testEnabled()) throw new BadRequestException("Meta's test number isn't set up on Munim.");
        connections.findActiveTest().stream().filter(t -> !t.getShopId().equals(shopId)).findFirst().ifPresent(t -> {
            throw new ConflictException("Meta's test number is being used by another firm. The Munim team can move it to this one.");
        });
        useTestNumber(shopId, false);
        return view(shopId, false);
    }

    /** The admin console: Meta's test number moves to this firm (from whichever firm had it). */
    public WhatsAppView giveTestNumber(Long shopId) {
        if (!settings.testEnabled()) throw new BadRequestException("Meta's test number isn't set up on Munim.");
        if (shopRepository.findById(shopId).filter(s -> s.getStatus() == Shop.Status.ACTIVE).isEmpty()) {
            throw new BadRequestException("Only a running firm can use the test number.");
        }
        for (WhatsAppConnection other : connections.findActiveTest()) {
            if (other.getShopId().equals(shopId)) continue;
            tx.executeWithoutResult(s -> {
                WhatsAppConnection c = connections.findById(other.getId()).orElseThrow();
                c.setStatus(WhatsAppConnection.Status.DISCONNECTED);
                c.setQrImage(null);
                c.setQrLink(null);
                c.setQrCode(null);
                connections.save(c);
                activity.record(c.getShopId(), ActivityAction.WHATSAPP_DISCONNECTED, "SHOP", c.getShopId(),
                        "Meta's test number · moved to another firm by the Munim team");
            });
        }
        useTestNumber(shopId, true);
        return adminView(shopId);
    }

    private void useTestNumber(Long shopId, boolean byAdmin) {
        WhatsAppConnection existing = connections.findByShopId(shopId).orElse(null);
        if (existing != null && existing.getMode() == WhatsAppConnection.Mode.TEST && existing.isConnected()
                && settings.testPhoneNumberId().equals(existing.getPhoneNumberId())) {
            return; // already
        }
        if (existing != null && existing.getMode() == WhatsAppConnection.Mode.LIVE
                && existing.getStatus() != WhatsAppConnection.Status.DISCONNECTED) {
            throw new ConflictException("This firm has its own WhatsApp number connected. Disconnect it before using the test number.");
        }
        String token = settings.testToken();
        String phoneId = settings.testPhoneNumberId();
        String waba = settings.testWabaId();
        WhatsAppGateway.PhoneNumber number = quietly(() -> gateway.phoneNumber(token, phoneId));
        // The test account's webhooks: harmless if already subscribed in the app dashboard.
        quietly(() -> { gateway.subscribeApp(token, waba); return null; });
        WhatsAppConnection saved = tx.execute(s -> {
            WhatsAppConnection c = connections.findByShopId(shopId).orElseGet(() -> WhatsAppConnection.builder().shopId(shopId).build());
            reset(c);
            c.setMode(WhatsAppConnection.Mode.TEST);
            c.setStatus(WhatsAppConnection.Status.CONNECTED);
            c.setWabaId(waba);
            c.setPhoneNumberId(phoneId);
            applyNumber(c, number);
            c.setCoexistence(false);
            c.setConnectedAt(Instant.now());
            c.setConnectedBy(activity.currentActor(shopId).userId());
            c.setCheckedAt(Instant.now());
            return connections.save(c);
        });
        finishSetup(saved.getShopId(), token);
        tx.executeWithoutResult(s -> activity.record(shopId,
                ActivityAction.WHATSAPP_CONNECTED, "SHOP", shopId,
                cut("Meta's test number · " + describe(saved), 500)));
        log.info("[WhatsApp] firm #{} uses Meta's test number", shopId);
    }

    /** The bill template and the QR code, after the number is saved: neither ever stops the connection. */
    private void finishSetup(Long shopId, String token) {
        WhatsAppConnection c = connections.findByShopId(shopId).orElseThrow();
        templates.ensure(c, token);
        makeQr(c, token);
        tx.executeWithoutResult(s -> connections.findByShopId(shopId).ifPresent(row -> {
            row.setTemplateName(c.getTemplateName());
            row.setTemplateLanguage(c.getTemplateLanguage());
            row.setTemplateId(c.getTemplateId());
            row.setTemplateStatus(c.getTemplateStatus());
            row.setTemplateCategory(c.getTemplateCategory());
            row.setTemplateReason(c.getTemplateReason());
            row.setQrCode(c.getQrCode());
            row.setQrLink(c.getQrLink());
            row.setQrImage(c.getQrImage());
            connections.save(row);
        }));
    }

    /** The "Send my bills" QR code and short link (one per firm: Meta allows 2,000 a number), its image kept. */
    private void makeQr(WhatsAppConnection c, String token) {
        try {
            WhatsAppGateway.Qr qr = gateway.createQr(token, c.getPhoneNumberId(), QR_MESSAGE);
            c.setQrCode(qr.code());
            c.setQrLink(qr.deepLink());
            if (qr.imageUrl() != null) {
                try {
                    byte[] png = gateway.downloadImage(qr.imageUrl());
                    c.setQrImage(png.length > 8 && png[1] == 'P' && png[2] == 'N' && png[3] == 'G' ? png : null);
                } catch (WhatsAppException e) {
                    log.info("[WhatsApp] firm #{}: the QR image wasn't fetched ({})", c.getShopId(), e.getMessage());
                }
            }
        } catch (WhatsAppException e) {
            log.warn("[WhatsApp] firm #{}: no QR code ({}: {})", c.getShopId(), e.code(), e.getMessage());
        }
    }

    // ───────────────────────────────────────────────────────────── changes ──

    /**
     * Disconnects the firm's number: no more sending, its QR code is deleted, the token wiped. Its
     * WhatsApp account stops sending webhooks to Munim only when no other firm's number is on it.
     */
    public WhatsAppView disconnect(Long shopId) {
        WhatsAppConnection c = accounts.current(shopId).orElseThrow(() -> new BadRequestException("No WhatsApp number is connected."));
        String token = accounts.usable(c) ? accounts.token(c) : null;
        if (token != null && c.getQrCode() != null) {
            quietly(() -> { gateway.deleteQr(token, c.getPhoneNumberId(), c.getQrCode()); return null; });
        }
        tx.executeWithoutResult(s -> {
            WhatsAppConnection row = connections.findById(c.getId()).orElseThrow();
            String was = describe(row);
            row.setStatus(WhatsAppConnection.Status.DISCONNECTED);
            row.setTokenEnc(null);
            // The two-step PIN stays (encrypted): the number is still registered with it at Meta, and
            // reconnecting it registers it again with the same PIN.
            row.setQrCode(null);
            row.setQrLink(null);
            row.setQrImage(null);
            row.setPausedUntil(null);
            row.setPausedReason(null);
            row.setProblem(null);
            connections.save(row);
            activity.record(shopId, ActivityAction.WHATSAPP_DISCONNECTED, "SHOP", shopId,
                    cut((row.getMode() == WhatsAppConnection.Mode.TEST ? "Meta's test number · " : "") + was, 500));
        });
        // The test account is the app's own: its webhooks stay for the next firm.
        if (token != null && c.getMode() == WhatsAppConnection.Mode.LIVE && c.getWabaId() != null) {
            synchronized (accountLock(c.getWabaId())) {
                boolean shared = connections.findActiveByWabaId(c.getWabaId()).stream().anyMatch(o -> !o.getShopId().equals(shopId));
                if (!shared) quietly(() -> { gateway.unsubscribeApp(token, c.getWabaId()); return null; });
            }
        }
        return view(shopId, false);
    }

    private Object accountLock(String wabaId) {
        return accountLocks.computeIfAbsent(wabaId, k -> new Object());
    }

    /** "Send bills on WhatsApp automatically". */
    public WhatsAppView setAutoSend(Long shopId, boolean on) {
        tx.executeWithoutResult(s -> {
            WhatsAppConnection c = accounts.current(shopId).orElseThrow(() -> new BadRequestException("No WhatsApp number is connected."));
            boolean was = Boolean.TRUE.equals(c.getAutoSend());
            if (was == on) return;
            c.setAutoSend(on);
            connections.save(c);
            activity.record(shopId, ActivityAction.WHATSAPP_SETTINGS_CHANGED, "SHOP", shopId, describe(c),
                    List.of(new ActivityChanges.Change("Send bills automatically", was ? "On" : "Off", on ? "On" : "Off")));
        });
        return view(shopId, false);
    }

    /** Asks Meta for the bill template (and the QR code) again, after a failure or a rejection. */
    public WhatsAppView retryTemplate(Long shopId) {
        WhatsAppConnection c = accounts.connected(shopId).orElseThrow(() -> new BadRequestException("No WhatsApp number is connected."));
        String token = accounts.token(c);
        if (token == null) throw new BadRequestException(WhatsAppErrors.plain(190));
        templates.ensure(c, token);
        if (c.getQrLink() == null || c.getQrImage() == null) makeQr(c, token);
        tx.executeWithoutResult(s -> {
            WhatsAppConnection row = connections.findById(c.getId()).orElseThrow();
            String before = row.getTemplateStatus();
            row.setTemplateName(c.getTemplateName());
            row.setTemplateLanguage(c.getTemplateLanguage());
            row.setTemplateId(c.getTemplateId());
            row.setTemplateStatus(c.getTemplateStatus());
            row.setTemplateCategory(c.getTemplateCategory());
            row.setTemplateReason(c.getTemplateReason());
            row.setQrCode(c.getQrCode());
            row.setQrLink(c.getQrLink());
            row.setQrImage(c.getQrImage());
            connections.save(row);
            activity.record(shopId, ActivityAction.WHATSAPP_SETTINGS_CHANGED, "SHOP", shopId, "Asked Meta for the bill template again",
                    List.of(new ActivityChanges.Change("Bill template", templateWords(before), templateWords(row.getTemplateStatus()))));
        });
        return view(shopId, false);
    }

    /** Reads the number's and the template's status from Meta (Settings' Check again). Changes only what Meta says. */
    private void check(Long shopId) {
        WhatsAppConnection c = accounts.connected(shopId).orElse(null);
        if (c == null) return;
        String token = accounts.token(c);
        if (token == null) return;
        WhatsAppGateway.PhoneNumber number;
        try {
            number = gateway.phoneNumber(token, c.getPhoneNumberId());
        } catch (WhatsAppException e) {
            if (WhatsAppErrors.needsReconnect(e.code())) sender.pauseIfNeeded(c.getPhoneNumberId(), shopId, e.code(), WhatsAppErrors.plain(e));
            return;
        }
        templates.refresh(c, token);
        tx.executeWithoutResult(s -> connections.findById(c.getId()).ifPresent(row -> {
            applyNumber(row, number);
            row.setTemplateId(c.getTemplateId());
            row.setTemplateStatus(c.getTemplateStatus());
            row.setTemplateCategory(c.getTemplateCategory());
            row.setTemplateReason(c.getTemplateReason());
            row.setCheckedAt(Instant.now());
            connections.save(row);
        }));
    }

    // ───────────────────────────────────────────────────────── bill panel ──

    /** What a bill's panel shows about WhatsApp from the firm's number. */
    public BillWhatsApp forBill(Long shopId, Long billId) {
        return tx.execute(s -> {
            Bill bill = billRepository.findByIdAndShopId(billId, shopId).orElseThrow(() -> new ResourceNotFoundException("Bill not found"));
            List<BillWhatsApp.Message> sent = messages.findByBillIdAndShopIdOrderByCreatedAtDescIdDesc(billId, shopId).stream()
                    .map(WhatsAppConnectService::message).toList();
            String to = bill.getCustomer() != null ? WhatsAppAccounts.pretty(WhatsAppAccounts.e164(bill.getCustomer().getPhone())) : null;
            boolean stopped = accounts.stopped(shopId, bill.getCustomer());
            if (!settings.enabled()) {
                return new BillWhatsApp("NOT_SET_UP", false, false, null, stopped, to, false, false, sent);
            }
            WhatsAppConnection c = accounts.current(shopId).orElse(null);
            if (c == null) return new BillWhatsApp("NOT_CONNECTED", false, false, null, stopped, to, false, false, sent);
            String cannot = sender.cannotSend(c, bill);
            boolean usable = c.isConnected() && accounts.usable(c);
            String state = usable ? "CONNECTED" : "NEEDS_RECONNECT";
            boolean window = usable && bill.getCustomer() != null && accounts.windowOpen(c, bill.getCustomer());
            return new BillWhatsApp(state, c.getMode() == WhatsAppConnection.Mode.TEST, cannot == null, cannot, stopped, to, window,
                    Boolean.TRUE.equals(c.getAutoSend()), sent);
        });
    }

    /** Send (again) by hand, then the panel's view. */
    public BillWhatsApp sendNow(Long shopId, Long billId) {
        sender.sendNow(shopId, billId, activity.currentActor(shopId));
        return forBill(shopId, billId);
    }

    private static BillWhatsApp.Message message(WhatsAppMessage m) {
        return new BillWhatsApp.Message(m.getId(), m.getKind() != null ? m.getKind().name() : null, m.getTrigger().name(), m.isAuto(),
                m.getStatus().name(), WhatsAppAccounts.pretty(m.getToNumber()), m.getErrorText(), m.getErrorCode(),
                iso(m.getCreatedAt()), iso(m.getSentAt()), iso(m.getDeliveredAt()), iso(m.getReadAt()), iso(m.getFailedAt()),
                iso(m.getNextAttemptAt()), m.isAuto() ? null : m.getRequestedByName(), m.getPricingType());
    }

    // ───────────────────────────────────────────────────────────── helpers ──

    private interface Call<T> {
        T run();
    }

    /** One step of connecting: Meta's refusal becomes a plain message naming the step. */
    private static <T> T step(String step, Call<T> call, String hint) {
        try {
            return call.run();
        } catch (WhatsAppException e) {
            // A bad parameter while connecting is Meta's to explain (an old code, a wrong id), not a bill's.
            boolean meta = e.code() == 100 || e.code() == 131008 || e.code() == 131009;
            // Meta's own words stay in the log (GraphClient), never on the page (owner, 12 Nov 2026).
            String plain = meta ? "Meta didn't accept the details sent at this step (code " + e.code() + ")." : WhatsAppErrors.plain(e);
            throw new BadRequestException("Connecting stopped at step " + step + ": " + plain + (hint != null ? " " + hint : ""));
        }
    }

    private static <T> T quietly(Call<T> call) {
        try {
            return call.run();
        } catch (WhatsAppException e) {
            return null;
        }
    }

    private static void reset(WhatsAppConnection c) {
        c.setTemplateId(null);
        c.setTemplateStatus(null);
        c.setTemplateCategory(null);
        c.setTemplateReason(null);
        c.setQrCode(null);
        c.setQrLink(null);
        c.setQrImage(null);
        c.setPausedUntil(null);
        c.setPausedReason(null);
        c.setPausedTemplatesOnly(null);
        c.setProblem(null);
        c.setTokenEnc(null);
        c.setPinEnc(null);
        c.setDisplayNumber(null);
        c.setVerifiedName(null);
        c.setQualityRating(null);
        c.setNumberStatus(null);
        c.setNameStatus(null);
        c.setLimitTier(null);
        if (c.getAutoSend() == null) c.setAutoSend(true);
    }

    private static void applyNumber(WhatsAppConnection c, WhatsAppGateway.PhoneNumber n) {
        if (n == null) return;
        if (n.displayNumber() != null) c.setDisplayNumber(cut(n.displayNumber(), 30));
        if (n.verifiedName() != null) c.setVerifiedName(cut(n.verifiedName(), 200));
        if (n.qualityRating() != null) c.setQualityRating(cut(n.qualityRating(), 20));
        if (n.status() != null) c.setNumberStatus(cut(n.status(), 30));
        if (n.nameStatus() != null) c.setNameStatus(cut(n.nameStatus(), 40));
        if (n.limitTier() != null) c.setLimitTier(cut(n.limitTier(), 30));
    }

    static String describe(WhatsAppConnection c) {
        String number = c.getDisplayNumber() != null ? c.getDisplayNumber() : "number " + c.getPhoneNumberId();
        return c.getVerifiedName() != null ? number + " · " + c.getVerifiedName() : number;
    }

    static String templateWords(String status) {
        if (status == null) return "None";
        return switch (status) {
            case "APPROVED" -> "Approved";
            case "FLAGGED" -> "Approved, but flagged by Meta for customers' feedback";
            case "PENDING", "IN_APPEAL" -> "Waiting for Meta";
            case "REJECTED" -> "Rejected";
            case "PAUSED" -> "Paused";
            case "DISABLED" -> "Switched off";
            case "DELETED", "PENDING_DELETION" -> "Deleted";
            case "ARCHIVED" -> "Archived";
            case "NOT_CREATED" -> "Not made";
            default -> status;
        };
    }

    private static String dataUrl(byte[] png) {
        return png == null || png.length == 0 ? null : "data:image/png;base64," + Base64.getEncoder().encodeToString(png);
    }

    private static String iso(Instant at) {
        return at != null ? at.toString() : null;
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }

    private static String cut(String s, int max) {
        return s == null || s.length() <= max ? s : s.substring(0, max - 1) + "…";
    }

    /** For the webhook: the firm's row with this number, when it's still the firm's. */
    Optional<WhatsAppConnection> byNumber(String phoneNumberId) {
        return connections.findActiveByPhoneNumberId(phoneNumberId);
    }
}
