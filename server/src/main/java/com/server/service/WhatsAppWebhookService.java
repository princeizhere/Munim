package com.server.service;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import com.server.exception.BadRequestException;
import com.server.exception.ForbiddenException;
import com.server.exception.PaymentsOffException;
import com.server.model.ActivityAction;
import com.server.model.Customer;
import com.server.model.WhatsAppConnection;
import com.server.model.WhatsAppContact;
import com.server.model.WhatsAppMessage;
import com.server.repository.CustomerRepository;
import com.server.repository.WhatsAppConnectionRepository;
import com.server.repository.WhatsAppContactRepository;
import com.server.repository.WhatsAppEventRepository;
import com.server.repository.WhatsAppMessageRepository;
import com.server.repository.WhatsAppOptOutRepository;
import com.server.security.Secrets;
import com.server.whatsapp.WhatsAppErrors;
import com.server.whatsapp.WhatsAppException;
import com.server.whatsapp.WhatsAppSettings;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * WhatsApp's webhook ({@code GET/POST /api/v1/public/whatsapp/webhook}), for every firm's number
 * (Munim's one app; each update names the number it's for, {@code metadata.phone_number_id}).
 * <ul>
 *   <li>GET: Meta's verification, answered with its challenge when the verify token matches.</li>
 *   <li>POST: the raw body must carry a valid {@code X-Hub-Signature-256} (HMAC-SHA256 with the
 *       app secret), else 400 and nothing is read. Each update is handled once
 *       ({@code whatsapp_events}), in the same transaction as what it changes.</li>
 *   <li>A customer's message opens the 24-hour window (the time is kept per firm number and
 *       customer) and sends their recent bills that never went ("Send my bills" from the firm's QR
 *       code). STOP, "please stop", "don't send my bills", "बंद करो"... (or the template's Stop
 *       button) stop their bills on WhatsApp, as Meta's policy requires: kept on their number (so it
 *       covers customers added with it later) and on the customers who have it. START, or a message
 *       that is just "Send my bills", starts them again. Nobody has to agree first: bills go to
 *       every customer with a mobile (no opt-in, owner 30 Oct 2026).</li>
 *   <li>Statuses move each bill's message on (sent → delivered → read, never back) or fail it with
 *       a plain reason, and keep what Meta charged it as. A status names Munim's send
 *       ({@code biz_opaque_callback_data}), so one whose answer from Meta was lost is still found.
 *       A PDF that failed because the 24-hour window had closed (131047) goes again with the bill
 *       template.</li>
 *   <li>The bill template's review, the number's quality, limit and name, and a number taken off
 *       Munim (partner removed, the Business app's link dropped) update the firm's connection.</li>
 * </ul>
 * Only database work happens here, so Meta hears back fast; bills it triggers are sent on
 * {@link WhatsAppSender}'s threads. A status for a message Munim hasn't finished saving yet is
 * left for Meta to send again (503 for that batch).
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class WhatsAppWebhookService {

    /** Words that don't change what a short message asks ("please stop", "stop ji"). */
    private static final Set<String> FILLER = Set.of("please", "pls", "plz", "kindly", "sir", "ji", "bhai", "bhaiya",
            "ok", "okay", "now", "ab", "abhi", "कृपया", "जी", "भाई");
    /**
     * A whole message (filler left out) asking for no more bills. Not a bare "don't send" or "don't
     * want" ("maal mat bhejo", "nahi chahiye"): the firm's number gets ordinary chats too.
     */
    private static final Pattern STOP_ALONE = Pattern.compile(
            "(stop|unsubscribe|opt ?out)( (sending|it|this|that|these|them|all|me|us))*"
                    + "|band|bandh|(band|bandh) (karo|kar do|kardo|kar dijiye|kijiye|karein|kare)|roko|rok do|rok dijiye"
                    + "|बंद|बंद (करो|कर दो|करें|कीजिए|कर दीजिए)|रोको|रोक दो|रोकें|रोकिए");
    /** A message about bills, messages or WhatsApp... */
    private static final Pattern ABOUT_BILLS = Pattern.compile("(^| )(bills?|messages?|msgs?|whatsapp|बिल|मैसेज|संदेश|व्हाट्सएप)( |$)");
    /** ...that says stop, or don't send, anywhere in it ("Stop bills on WhatsApp", "don't send my bills", "bill mat bhejo"). */
    private static final Pattern STOP_WITHIN = Pattern.compile(
            "(^| )(stop|unsubscribe|opt ?out|no more|don't send|do not send|dont send|don't want|do not want|dont want|never send"
                    + "|(band|bandh) (karo|kar do|kardo|kar dijiye|kijiye|karein|kare)|roko|rok do"
                    + "|(mat|na|nahi|nahin) bhej\\S*|(nahi|nahin|nhi) chahiye|बंद कर\\S*|रोक\\S*|(मत|ना|न) भेज\\S*|(नहीं|नही) चाहिए)( |$)");
    /** A whole message (filler left out) asking for bills again: START, or just "Send my bills" (the firm's QR code or link). */
    private static final Pattern START = Pattern.compile(
            "(start|resume|subscribe|unstop)( (sending|again|whatsapp|bills?|messages?|on))*"
                    + "|(chalu|shuru)( (karo|kar do|kardo))?|(चालू|शुरू)( (करो|कर दो|करें))?"
                    + "|send (me )?(my )?bills?( again| on whatsapp)?");
    /** A status for a message that isn't saved yet, younger than this, is left for Meta to send again. */
    private static final Duration UNKNOWN_STATUS_WAIT = Duration.ofMinutes(10);

    private final WhatsAppSettings settings;
    private final ObjectMapper objectMapper;
    private final WhatsAppEventRepository events;
    private final WhatsAppConnectionRepository connections;
    private final WhatsAppContactRepository contacts;
    private final WhatsAppMessageRepository messages;
    private final WhatsAppOptOutRepository optOuts;
    private final CustomerRepository customerRepository;
    private final com.server.repository.BillRepository billRepository;
    private final WhatsAppSender sender;
    private final ActivityService activity;
    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;

    /** What one delivery did. {@code retry}: answer non-200, so Meta sends it again. */
    public record Outcome(String summary, boolean retry) {}

    /** Meta's GET verification: its challenge back when the verify token matches; 403 otherwise. */
    public String challenge(String mode, String token, String challenge) {
        if (!settings.webhookEnabled()) throw new PaymentsOffException("Not available.");
        if (!"subscribe".equals(mode) || challenge == null || !settings.verifyChallenge(token)) {
            log.warn("[WhatsApp] webhook verification refused: the verify token doesn't match");
            throw new ForbiddenException("Verification failed");
        }
        return challenge;
    }

    public Outcome handle(byte[] body, String signature) {
        if (!settings.webhookEnabled()) throw new PaymentsOffException("Not available.");
        if (!settings.verifySignature(body, signature)) {
            log.warn("[WhatsApp] webhook refused: its signature doesn't match");
            throw new BadRequestException("Invalid signature");
        }
        JsonNode root;
        try {
            root = objectMapper.readTree(body);
        } catch (JacksonException e) {
            throw new BadRequestException("Invalid body");
        }
        if (root == null || !"whatsapp_business_account".equals(root.path("object").asString())) return new Outcome("ignored", false);
        Counts n = new Counts();
        for (JsonNode entry : root.path("entry")) {
            String wabaId = entry.path("id").asString(null);
            String time = entry.path("time").asString("");
            for (JsonNode change : entry.path("changes")) {
                String field = change.path("field").asString("");
                JsonNode value = change.path("value");
                try {
                    switch (field) {
                        case "messages" -> messagesChange(value, n);
                        case "message_template_status_update", "template_category_update", "phone_number_quality_update",
                             "phone_number_name_update", "account_update" ->
                                once("chg:" + Secrets.sha256Hex(field + "|" + wabaId + "|" + time + "|" + value), n,
                                        () -> accountChange(field, wabaId, value));
                        default -> n.ignored++;
                    }
                } catch (RuntimeException e) {
                    n.failed++;
                    log.warn("[WhatsApp] webhook {} update failed: {}", field, e.toString());
                }
            }
        }
        String summary = n.toString();
        if (n.handled + n.failed + n.deferred > 0) log.info("[WhatsApp] webhook: {}", summary);
        return new Outcome(summary, n.failed > 0 || n.deferred > 0);
    }

    private static final class Counts {
        int handled, repeated, ignored, failed, deferred;

        @Override
        public String toString() {
            return handled + " handled, " + repeated + " already handled, " + ignored + " ignored"
                    + (deferred > 0 ? ", " + deferred + " left for later" : "") + (failed > 0 ? ", " + failed + " failed" : "");
        }
    }

    /** Claims {@code key} and does {@code work} in one transaction: a repeat does nothing, a failure frees the key. */
    private void once(String key, Counts n, Runnable work) {
        Boolean first = tx.execute(s -> {
            if (events.claim(key.length() > 300 ? key.substring(0, 300) : key) == 0) return false;
            work.run();
            return true;
        });
        if (Boolean.TRUE.equals(first)) n.handled++;
        else n.repeated++;
    }

    // ──────────────────────────────────────────────────── messages field ──

    private void messagesChange(JsonNode value, Counts n) {
        String phoneNumberId = value.path("metadata").path("phone_number_id").asString(null);
        WhatsAppConnection conn = phoneNumberId == null ? null : connections.findActiveByPhoneNumberId(phoneNumberId).orElse(null);
        if (conn == null) {
            n.ignored += value.path("messages").size() + value.path("statuses").size();
            return;
        }
        Map<String, JsonNode> people = new HashMap<>();
        for (JsonNode c : value.path("contacts")) {
            String wa = c.path("wa_id").asString(null);
            String user = c.path("user_id").asString(null);
            if (wa != null) people.put(wa, c);
            if (user != null) people.put("u:" + user, c);
        }
        for (JsonNode m : value.path("messages")) {
            String id = m.path("id").asString(null);
            if (id == null || "system".equals(m.path("type").asString())) {
                n.ignored++;
                continue;
            }
            List<Long> wrote = new ArrayList<>();
            boolean[] stopped = {false};
            once("in:" + id, n, () -> {
                Inbound in = inbound(conn, m, people);
                wrote.addAll(in.customers());
                stopped[0] = in.stopped();
            });
            if (!wrote.isEmpty()) sender.customerMessaged(conn.getShopId(), wrote);
            if (stopped[0]) sender.confirmStop(conn.getShopId(), m.path("from").asString(null));
        }
        for (JsonNode s : value.path("statuses")) {
            String id = s.path("id").asString(null);
            String status = s.path("status").asString("").toLowerCase(Locale.ROOT);
            if (id == null || status.isEmpty()) {
                n.ignored++;
                continue;
            }
            if (messages.findByWaMessageId(id).isEmpty() && lost(conn, s) == null) {
                // Munim may still be saving the id Meta just gave it; anything older isn't Munim's (a
                // message sent from the WhatsApp Business app, say).
                Instant at = epoch(s.path("timestamp"));
                if (at != null && at.isAfter(Instant.now().minus(UNKNOWN_STATUS_WAIT))) n.deferred++;
                else n.ignored++;
                continue;
            }
            Long[] withTemplate = {null};
            once("st:" + id + ":" + status, n, () -> withTemplate[0] = status(conn, id, status, s));
            if (withTemplate[0] != null) sender.windowClosed(withTemplate[0]);
        }
    }

    /** What a customer's message did: the customers whose unsent bills now go (none who stopped), and whether it was a STOP. */
    private record Inbound(List<Long> customers, boolean stopped) {}

    /** The message's words: lower case, curly quotes straight, punctuation out (letters and Hindi marks stay), one space between. */
    static String words(String text) {
        if (text == null) return "";
        return text.toLowerCase(Locale.ROOT).replace('’', '\'').replace('‘', '\'')
                .replaceAll("[^\\p{L}\\p{M}\\p{N}' ]+", " ").replaceAll("\\s+", " ").trim();
    }

    private static String withoutFiller(String words) {
        return String.join(" ", java.util.Arrays.stream(words.split(" ")).filter(w -> !FILLER.contains(w)).toList());
    }

    /** The customer asks for no more bills on WhatsApp (checked before {@link #asksToStart}). */
    static boolean asksToStop(String text) {
        String w = words(text);
        if (w.isEmpty()) return false;
        return STOP_ALONE.matcher(withoutFiller(w)).matches() || (ABOUT_BILLS.matcher(w).find() && STOP_WITHIN.matcher(w).find());
    }

    /** The whole message asks for bills again (START, "Send my bills"), and nothing in it says stop. */
    static boolean asksToStart(String text) {
        return !asksToStop(text) && START.matcher(withoutFiller(words(text))).matches();
    }

    /**
     * A customer's message: the window opens, and a STOP (or START) is noted on their number and on
     * the customers with that number.
     */
    private Inbound inbound(WhatsAppConnection conn, JsonNode m, Map<String, JsonNode> people) {
        String from = m.path("from").asString(null);
        String userId = m.path("from_user_id").asString(m.path("user_id").asString(null));
        JsonNode person = from != null && people.containsKey(from) ? people.get(from) : userId != null ? people.get("u:" + userId) : null;
        if (userId == null && person != null) userId = person.path("user_id").asString(null);
        if (from == null && userId == null) return new Inbound(List.of(), false);
        String name = person != null ? person.path("profile").path("name").asString(null) : null;
        Instant at = epoch(m.path("timestamp"));
        if (at == null || at.isAfter(Instant.now())) at = Instant.now();
        String text = text(m);
        boolean stop = asksToStop(text);
        boolean again = asksToStart(text);
        // Kept on the number too ("91" and the 10 digits, as WhatsApp sends it): it covers whoever has it now or later.
        String waNumber = from != null ? cut(from, 20) : null;
        // In the order they were written (webhooks can come out of order): a START never undoes a later STOP.
        if (waNumber != null && stop) optOuts.stop(conn.getShopId(), waNumber, at);
        else if (waNumber != null && again) optOuts.start(conn.getShopId(), waNumber, at);
        boolean numberStopped = waNumber != null && optOuts.existsByShopIdAndWaNumber(conn.getShopId(), waNumber);

        String key = from != null ? from : "u:" + userId;
        WhatsAppContact contact = contacts.findByPhoneNumberIdAndContactKey(conn.getPhoneNumberId(), key)
                .orElseGet(() -> WhatsAppContact.builder().shopId(conn.getShopId()).phoneNumberId(conn.getPhoneNumberId())
                        .contactKey(cut(key, 160)).build());
        if (contact.getLastInboundAt() == null || at.isAfter(contact.getLastInboundAt())) contact.setLastInboundAt(at);
        if (from != null) contact.setWaId(cut(from, 20));
        if (userId != null) contact.setUserId(cut(userId, 160));
        if (name != null) contact.setProfileName(cut(name, 150));
        contact.setShopId(conn.getShopId());
        contact.setLastText(cut(text, 200));
        contacts.save(contact);

        List<Customer> customers = match(conn.getShopId(), from, userId);
        String who = (name != null ? name : "Customer") + " on WhatsApp";
        ActivityService.Actor actor = new ActivityService.Actor(null, cut(who, 150), ActivityService.CUSTOMER_ROLE);
        String number = from != null ? WhatsAppAccounts.pretty("+" + from) : "their WhatsApp";
        String said = cut(text, 40);
        List<Long> send = new ArrayList<>();
        for (Customer c : customers) {
            if (userId != null && c.getWhatsappUserId() == null) c.setWhatsappUserId(cut(userId, 160));
            // A STOP kept before 4 Nov 2026 holds when it came, not when it was written: not compared.
            boolean ordered = c.isWhatsappStopMessageTime();
            if (stop && c.getWhatsappStoppedAt() != null && (!ordered || at.isAfter(c.getWhatsappStoppedAt()))) {
                c.setWhatsappStoppedAt(at); // a later STOP again: a START written before it doesn't undo it
                c.setWhatsappStopMessageTime(true);
            } else if (stop && c.getWhatsappStoppedAt() == null) {
                // Their opt-out stands (Meta's policy) until they reply START or just "Send my bills".
                c.setWhatsappStoppedAt(at);
                c.setWhatsappStopMessageTime(true);
                activity.recordAs(actor, conn.getShopId(), ActivityAction.CUSTOMER_WHATSAPP_STOPPED, "CUSTOMER", c.getId(),
                        cut(c.getName() + " · " + number + " · sent \"" + said + "\"", 500),
                        List.of(new ActivityChanges.Change("Bills on WhatsApp", "On", "Off (replied STOP)")));
            } else if (again && c.getWhatsappStoppedAt() != null && (!ordered || !c.getWhatsappStoppedAt().isAfter(at))) {
                c.setWhatsappStoppedAt(null);
                c.setWhatsappStopMessageTime(false);
                activity.recordAs(actor, conn.getShopId(), ActivityAction.CUSTOMER_WHATSAPP_RESUMED, "CUSTOMER", c.getId(),
                        cut(c.getName() + " · " + number + " · sent \"" + said + "\"", 500),
                        List.of(new ActivityChanges.Change("Bills on WhatsApp", "Off (replied STOP)", "On")));
            }
            if (c.getWhatsappStoppedAt() == null && !numberStopped) send.add(c.getId());
            customerRepository.save(c);
        }
        return new Inbound(send, stop);
    }

    /** The firm's customers with this WhatsApp number (any way it was typed), else with this Meta user id. */
    private List<Customer> match(Long shopId, String waId, String userId) {
        Set<Long> ids = new LinkedHashSet<>();
        if (waId != null && waId.length() >= 10) {
            String last10 = waId.substring(waId.length() - 10);
            for (Long id : jdbc.queryForList("SELECT id FROM customers WHERE shop_id = ? AND phone IS NOT NULL"
                    + " AND regexp_replace(phone, '\\D', '', 'g') LIKE ?", Long.class, shopId, "%" + last10)) ids.add(id);
        }
        List<Customer> out = new ArrayList<>();
        for (Customer c : customerRepository.findAllById(ids)) {
            if (waId.equals(WhatsAppService.waNumber(c.getPhone()))) out.add(c);
        }
        if (out.isEmpty() && userId != null) {
            for (Long id : jdbc.queryForList("SELECT id FROM customers WHERE shop_id = ? AND whatsapp_user_id = ?", Long.class, shopId, userId)) {
                customerRepository.findById(id).ifPresent(out::add);
            }
        }
        return out;
    }

    /** What the customer wrote or tapped (a text, the template's Stop button, a reply button), or null. */
    private static String text(JsonNode m) {
        for (String path : List.of("/text/body", "/button/text", "/button/payload", "/interactive/button_reply/title",
                "/interactive/list_reply/title", "/document/caption", "/image/caption")) {
            JsonNode v = m.at(path);
            if (v.isString() && !v.asString().isBlank()) return v.asString();
        }
        return null;
    }

    /**
     * Munim's send that a status names ({@code biz_opaque_callback_data}) but whose message id Munim
     * never saved: Meta's answer was lost, or a send that seemed to fail went after all. Not one
     * being sent right now: its id is about to be saved, so its status waits like any unknown one.
     */
    private WhatsAppMessage lost(WhatsAppConnection conn, JsonNode s) {
        Long id = WhatsAppSender.referenced(s.path("biz_opaque_callback_data").asString(null));
        if (id == null) return null;
        return messages.findById(id)
                .filter(m -> m.getShopId().equals(conn.getShopId()) && m.getWaMessageId() == null)
                .filter(m -> m.getStatus() != WhatsAppMessage.Status.SENDING || Objects.equals(m.getErrorCode(), WhatsAppException.NO_ANSWER))
                .orElse(null);
    }

    /**
     * A status for one of Munim's messages: forward only (sent → delivered → read), or failed with
     * the reason. Returns a PDF send that failed because the 24-hour window had closed (131047), to
     * go again with the bill template; else null.
     */
    private Long status(WhatsAppConnection conn, String waMessageId, String status, JsonNode s) {
        // Locked: a status read while another of the message's statuses is being saved would write it back.
        WhatsAppMessage m = messages.findByWaMessageIdForUpdate(waMessageId).orElse(null);
        if (m == null) {
            m = lost(conn, s);
            if (m == null) return null;
            m.setWaMessageId(cut(waMessageId, 200));
            m.setNextAttemptAt(null);
            // It went after all: not to be sent again, nor shown as failed (unless this status says so).
            if (!"failed".equals(status) && (m.getStatus() != WhatsAppMessage.Status.FAILED || revivable(m))) {
                m.setStatus(WhatsAppMessage.Status.SENT);
                m.setErrorCode(null);
                m.setErrorText(null);
                m.setFailedAt(null);
            }
        }
        Long withTemplate = null;
        Instant at = epoch(s.path("timestamp"));
        if (at == null) at = Instant.now();
        JsonNode pricing = s.path("pricing");
        if (pricing.isObject()) {
            if (pricing.hasNonNull("category")) m.setPricingCategory(cut(pricing.path("category").asString(), 40));
            if (pricing.hasNonNull("type")) m.setPricingType(cut(pricing.path("type").asString(), 40));
            if (pricing.has("billable")) m.setBillable(pricing.path("billable").asBoolean(false));
        }
        int rank = m.getStatus().rank();
        switch (status) {
            case "sent" -> {
                if (m.getSentAt() == null) m.setSentAt(at);
                if (rank < 1 && m.getStatus() != WhatsAppMessage.Status.FAILED) m.setStatus(WhatsAppMessage.Status.SENT);
            }
            case "delivered" -> {
                m.setDeliveredAt(m.getDeliveredAt() == null ? at : m.getDeliveredAt());
                if (rank < 2) delivered(m, WhatsAppMessage.Status.DELIVERED);
            }
            case "read", "played" -> {
                if (m.getDeliveredAt() == null) m.setDeliveredAt(at);
                m.setReadAt(m.getReadAt() == null ? at : m.getReadAt());
                if (rank < 3) delivered(m, WhatsAppMessage.Status.READ);
            }
            case "failed" -> {
                if (rank >= 2) break; // it reached the phone: a late failure doesn't undo that
                JsonNode err = s.path("errors").path(0);
                Integer code = metaCode(err.path("code"));
                // Without Meta's code it's a failure in plain words, never a reason to pause the firm. Meta's
                // own title stays in errorDetail and the log, never on the page (owner, 12 Nov 2026).
                String plain = code != null ? WhatsAppErrors.plain(code)
                        : "WhatsApp couldn't deliver this bill. Send it again, or from your own WhatsApp.";
                String detail = err.path("error_data").path("details").asString(err.path("message").asString(null));
                boolean wasPdf = m.getStatus() != WhatsAppMessage.Status.FAILED && m.getKind() == WhatsAppMessage.Kind.DOCUMENT;
                m.setStatus(WhatsAppMessage.Status.FAILED);
                m.setErrorCode(code);
                m.setErrorText(cut(plain, 400));
                m.setErrorDetail(cut(detail, 400));
                m.setFailedAt(at);
                activity.recordAs(new ActivityService.Actor(null, "WhatsApp", null), m.getShopId(), ActivityAction.BILL_WHATSAPP_FAILED,
                        "BILL", m.getBillId(), cut(billLine(m) + " · " + plain, 500), List.of());
                if (code != null) sender.pauseIfNeeded(conn.getPhoneNumberId(), m.getShopId(), code, plain);
                if (code != null && wasPdf && WhatsAppErrors.next(code) == WhatsAppErrors.Next.USE_TEMPLATE) withTemplate = m.getId();
            }
            default -> { /* deleted, warning...: nothing to show */ }
        }
        messages.save(m);
        return withTemplate;
    }

    /** Meta's error code, or null when the status has none. */
    private static Integer metaCode(JsonNode code) {
        if (code.isIntegralNumber()) return code.asInt();
        return code.isString() && code.asString().matches("\\d{1,9}") ? Integer.valueOf(code.asString()) : null;
    }

    /**
     * Whether a failed send may count as delivered after all: not an automatic one while another
     * automatic send of the bill stands (one may stand, uk_whatsapp_messages_auto). Its late status
     * is then stale and only kept on the row's times.
     */
    private boolean revivable(WhatsAppMessage m) {
        return !m.isAuto() || !messages.otherAutoStands(m.getBillId(), m.getId());
    }

    private void delivered(WhatsAppMessage m, WhatsAppMessage.Status to) {
        if (m.getStatus() == WhatsAppMessage.Status.FAILED) {
            if (!revivable(m)) return;
            m.setErrorCode(null);
            m.setErrorText(null);
            m.setFailedAt(null);
        }
        if (m.getSentAt() == null) m.setSentAt(m.getDeliveredAt());
        m.setStatus(to);
    }

    /** The bill in one line, as its other entries have it ("B-... · Ram Traders · Rs 800"). */
    private String billLine(WhatsAppMessage m) {
        return billRepository.findByIdAndShopId(m.getBillId(), m.getShopId()).map(BillService::line).orElse("Bill #" + m.getBillId());
    }

    // ─────────────────────────────────────── template, number and account ──

    private void accountChange(String field, String wabaId, JsonNode v) {
        if (wabaId == null) return;
        for (WhatsAppConnection c : connections.findActiveByWabaId(wabaId)) {
            String said = switch (field) {
                case "message_template_status_update" -> templateStatus(c, v);
                case "template_category_update" -> templateCategory(c, v);
                case "phone_number_quality_update" -> quality(c, v);
                case "phone_number_name_update" -> name(c, v);
                case "account_update" -> account(c, v);
                default -> null;
            };
            connections.save(c);
            if (said != null) {
                activity.recordAs(new ActivityService.Actor(null, "WhatsApp", null), c.getShopId(), ActivityAction.WHATSAPP_STATUS_CHANGED,
                        "SHOP", c.getShopId(), cut(said, 500), List.of());
            }
        }
    }

    private String templateStatus(WhatsAppConnection c, JsonNode v) {
        String name = v.path("message_template_name").asString("");
        String id = v.path("message_template_id").asString("");
        boolean ours = name.equals(c.getTemplateName()) || (!id.isEmpty() && id.equals(c.getTemplateId()));
        if (!ours) return null;
        String before = c.getTemplateStatus();
        WhatsAppTemplates.apply(c, id.isEmpty() ? null : id, v.path("event").asString(null),
                v.path("message_template_category").asString(null), v.path("reason").asString(null));
        if (java.util.Objects.equals(before, c.getTemplateStatus())) return null;
        String category = "MARKETING".equals(c.getTemplateCategory()) ? " (Meta made it a MARKETING template: costlier)" : "";
        return "Bill template · " + WhatsAppConnectService.templateWords(c.getTemplateStatus()) + category
                + (c.getTemplateReason() != null ? " · " + c.getTemplateReason() : "");
    }

    private String templateCategory(WhatsAppConnection c, JsonNode v) {
        String name = v.path("message_template_name").asString("");
        if (!name.equals(c.getTemplateName())) return null;
        String category = v.path("new_category").asString(v.path("correct_category").asString(null));
        if (category == null) return null;
        c.setTemplateCategory(category.toUpperCase(Locale.ROOT));
        return "Bill template · Meta changed its category to " + c.getTemplateCategory();
    }

    private String quality(WhatsAppConnection c, JsonNode v) {
        if (!sameNumber(c, v.path("display_phone_number").asString(null))) return null;
        String limit = v.path("current_limit").asString(null);
        if (limit != null) c.setLimitTier(cut(limit, 30));
        String event = v.path("event").asString("");
        if ("FLAGGED".equals(event)) c.setQualityRating("RED");
        else if ("UNFLAGGED".equals(event)) c.setQualityRating("GREEN");
        return event.isEmpty() ? null : "Number quality · " + event.toLowerCase(Locale.ROOT).replace('_', ' ')
                + (limit != null ? " · limit " + WhatsAppConnectService.limitLabel(limit) : "");
    }

    private String name(WhatsAppConnection c, JsonNode v) {
        if (!sameNumber(c, v.path("display_phone_number").asString(null))) return null;
        String decision = v.path("decision").asString(null);
        if (decision == null) return null;
        c.setNameStatus(cut(decision, 40));
        String requested = v.path("requested_verified_name").asString(null);
        if ("APPROVED".equalsIgnoreCase(decision) && requested != null) c.setVerifiedName(cut(requested, 200));
        return "Display name " + decision.toLowerCase(Locale.ROOT) + (requested != null ? " · " + requested : "")
                + (v.hasNonNull("rejection_reason") ? " · " + v.path("rejection_reason").asString() : "");
    }

    /** The number taken off Munim (partner removed, the Business app link dropped...): the owner must reconnect. */
    private String account(WhatsAppConnection c, JsonNode v) {
        String event = v.path("event").asString("").toUpperCase(Locale.ROOT);
        String number = v.path("phone_number").asString(null);
        if (number != null && !sameNumber(c, number)) return null;
        boolean cut = event.contains("REMOVED") || event.contains("OFFBOARD") || event.contains("UNINSTALL")
                || event.contains("DISCONNECT") || event.contains("DELETED") || event.contains("INACTIVITY");
        boolean restricted = event.contains("VIOLATION") || event.contains("RESTRICT") || event.contains("DISABLED");
        if (cut && c.getStatus() == WhatsAppConnection.Status.CONNECTED) {
            c.setStatus(WhatsAppConnection.Status.NEEDS_RECONNECT);
            c.setProblem(Boolean.TRUE.equals(c.getCoexistence())
                    ? "WhatsApp disconnected your number from Munim (" + event + "). Open WhatsApp Business on the phone, then reconnect "
                    + "in Settings → WhatsApp. The link drops when the app isn't opened for about 14 days."
                    : "WhatsApp disconnected your number from Munim (" + event + "). Reconnect it in Settings → WhatsApp.");
            return "Needs reconnecting · " + event;
        }
        if (restricted) {
            c.setPausedUntil(Instant.now().plus(Duration.ofHours(24)));
            c.setPausedReason(WhatsAppErrors.plain(368));
            c.setPausedTemplatesOnly(false);
            return "Account restricted by Meta · " + event;
        }
        return null;
    }

    private static boolean sameNumber(WhatsAppConnection c, String display) {
        if (display == null || c.getDisplayNumber() == null) return display == null;
        return digits(display).endsWith(last10(digits(c.getDisplayNumber())));
    }

    private static String digits(String s) {
        return s == null ? "" : s.replaceAll("\\D", "");
    }

    private static String last10(String d) {
        return d.length() > 10 ? d.substring(d.length() - 10) : d;
    }

    private static Instant epoch(JsonNode n) {
        try {
            long v = n.isNumber() ? n.asLong() : Long.parseLong(n.asString(""));
            return v > 0 ? Instant.ofEpochSecond(v) : null;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static String cut(String s, int max) {
        return s == null || s.length() <= max ? s : s.substring(0, max - 1) + "…";
    }
}
