package com.server;

import com.server.whatsapp.WhatsAppException;
import com.server.whatsapp.WhatsAppGateway;
import org.springframework.context.annotation.Primary;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Meta's Graph API in every server test: found by the component scan (it's under com.server) and
 * preferred over the HTTP client, so no test ever calls Meta. It answers like Meta and keeps what it
 * was asked, for the tests to check. {@link #failNext} makes the next calls of one kind refuse with
 * a Meta error code ({@link WhatsAppException#NO_ANSWER}: an answer without one, as an HTML 503 page);
 * {@link #loseAnswer} makes the next message go to the customer while its answer is lost.
 */
@Primary
@Component
public class StubWhatsAppGateway implements WhatsAppGateway {

    /** A message sent: the token, the number it went from, to whom, a document or a template, and what it said. */
    public record SentCall(String token, String phoneNumberId, String to, String kind, String mediaId, String fileName,
                           String caption, String template, List<String> values, String messageId, String reference) {}

    public record RegisterCall(String token, String phoneNumberId, String pin) {}

    /** A tiny PNG, as Meta's CDN answers for a QR code image. */
    public static final byte[] PNG = java.util.Base64.getDecoder().decode(
            "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNk+M9QDwADhgGAWjR9awAAAABJRU5ErkJggg==");

    private final AtomicInteger ids = new AtomicInteger();
    /** Message ids are unique in the database across runs (the test database is kept between them). */
    private static final String RUN = Long.toHexString(System.nanoTime()) + Integer.toHexString(new java.util.Random().nextInt());
    public final List<String> exchanged = new CopyOnWriteArrayList<>();
    public final List<String> subscribed = new CopyOnWriteArrayList<>();
    public final List<String> unsubscribed = new CopyOnWriteArrayList<>();
    /** The numbers (ids) in each WhatsApp account, as the business token reads them; an account not listed has 800100200. */
    public final Map<String, List<String>> numbers = new ConcurrentHashMap<>();
    /** Message kinds ("document", "template") whose next send reaches the customer but whose answer is lost. */
    public final java.util.Set<String> loseAnswer = ConcurrentHashMap.newKeySet();
    public final List<RegisterCall> registered = new CopyOnWriteArrayList<>();
    public final List<String> synced = new CopyOnWriteArrayList<>();
    public final List<TemplateRequest> templatesCreated = new CopyOnWriteArrayList<>();
    public final List<byte[]> uploads = new CopyOnWriteArrayList<>();
    public final List<SentCall> sent = new CopyOnWriteArrayList<>();
    public final List<String> qrsCreated = new CopyOnWriteArrayList<>();
    /** Plain texts sent ("+91...: words"), e.g. the STOP reply. */
    public final List<String> texts = new CopyOnWriteArrayList<>();
    /** Templates Meta already has, by WhatsApp account id. */
    public final Map<String, Template> existingTemplates = new ConcurrentHashMap<>();
    /** The category Meta gives a new template (UTILITY unless a test says MARKETING). */
    public volatile String newTemplateCategory = "UTILITY";
    public volatile String newTemplateStatus = "PENDING";
    /** Call kind ("exchange", "register", "upload", "document", "template", "subscribe"...) → error codes to throw, in order. */
    public final Map<String, List<Integer>> failNext = new ConcurrentHashMap<>();

    public void reset() {
        exchanged.clear();
        subscribed.clear();
        unsubscribed.clear();
        numbers.clear();
        loseAnswer.clear();
        registered.clear();
        synced.clear();
        templatesCreated.clear();
        uploads.clear();
        sent.clear();
        qrsCreated.clear();
        texts.clear();
        existingTemplates.clear();
        failNext.clear();
        newTemplateCategory = "UTILITY";
        newTemplateStatus = "PENDING";
    }

    public void fail(String kind, Integer... codes) {
        failNext.put(kind, new CopyOnWriteArrayList<>(List.of(codes)));
    }

    private void maybeFail(String kind) {
        List<Integer> codes = failNext.get(kind);
        if (codes != null && !codes.isEmpty()) {
            int code = codes.remove(0);
            if (code == WhatsAppException.NO_ANSWER) throw new WhatsAppException(code, 503, "HTTP 503", null);
            throw new WhatsAppException(code, 400, "Stub refused " + kind + " (" + code + ")", "stub details");
        }
    }

    @Override
    public String exchangeCode(String code) {
        maybeFail("exchange");
        exchanged.add(code);
        return "EAAG-business-token-" + code;
    }

    @Override
    public List<String> grantedWabaIds(String token) {
        return List.of("900100200");
    }

    @Override
    public List<PhoneNumber> phoneNumbers(String token, String wabaId) {
        maybeFail("numbers");
        return numbers.getOrDefault(wabaId, List.of("800100200")).stream().map(id -> phoneNumber(token, id)).toList();
    }

    @Override
    public PhoneNumber phoneNumber(String token, String phoneNumberId) {
        maybeFail("number");
        return new PhoneNumber(phoneNumberId, "+91 98111 22233", "Stub Traders", "GREEN", "CONNECTED", "APPROVED",
                "TIER_250", "CLOUD_API");
    }

    @Override
    public void subscribeApp(String token, String wabaId) {
        maybeFail("subscribe");
        subscribed.add(wabaId);
    }

    @Override
    public void unsubscribeApp(String token, String wabaId) {
        unsubscribed.add(wabaId);
    }

    @Override
    public void register(String token, String phoneNumberId, String pin) {
        maybeFail("register");
        registered.add(new RegisterCall(token, phoneNumberId, pin));
    }

    @Override
    public void syncBusinessApp(String token, String phoneNumberId, String syncType) {
        synced.add(syncType);
    }

    @Override
    public Template findTemplate(String token, String wabaId, String name, String language) {
        maybeFail("findTemplate");
        Template t = existingTemplates.get(wabaId);
        return t != null && t.name().equals(name) ? t : null;
    }

    @Override
    public String uploadSample(String token, byte[] bytes, String fileName, String mimeType) {
        maybeFail("sample");
        return "4::sample-" + bytes.length;
    }

    @Override
    public Template createTemplate(String token, String wabaId, TemplateRequest request) {
        maybeFail("createTemplate");
        templatesCreated.add(request);
        Template t = new Template("tpl" + ids.incrementAndGet(), request.name(), newTemplateStatus, newTemplateCategory, null);
        existingTemplates.put(wabaId, t);
        return t;
    }

    @Override
    public String uploadMedia(String token, String phoneNumberId, byte[] bytes, String mimeType, String fileName) {
        maybeFail("upload");
        uploads.add(bytes);
        return "media" + ids.incrementAndGet();
    }

    @Override
    public Sent sendDocument(String token, String phoneNumberId, String to, String mediaId, String fileName, String caption,
                             String reference) {
        maybeFail("document");
        String id = "wamid.STUB" + RUN + "." + ids.incrementAndGet();
        sent.add(new SentCall(token, phoneNumberId, to, "document", mediaId, fileName, caption, null, null, id, reference));
        return answer("document", id, to);
    }

    @Override
    public Sent sendTemplate(String token, String phoneNumberId, String to, String template, String language,
                             String mediaId, String fileName, List<String> bodyValues, String reference) {
        maybeFail("template");
        String id = "wamid.STUB" + RUN + "." + ids.incrementAndGet();
        sent.add(new SentCall(token, phoneNumberId, to, "template", mediaId, fileName, null, template, bodyValues, id, reference));
        return answer("template", id, to);
    }

    /** Meta's answer to a message it took, or (see {@link #loseAnswer}) none: the read timed out. */
    private Sent answer(String kind, String id, String to) {
        if (loseAnswer.remove(kind)) throw new WhatsAppException("WhatsApp didn't answer", new java.io.IOException("Read timed out"), true);
        return new Sent(id, to.replace("+", ""));
    }

    @Override
    public Sent sendText(String token, String phoneNumberId, String to, String body) {
        String id = "wamid.STUB" + RUN + "." + ids.incrementAndGet();
        texts.add(to + ": " + body);
        return new Sent(id, to.replace("+", ""));
    }

    @Override
    public Qr createQr(String token, String phoneNumberId, String prefilledMessage) {
        maybeFail("qr");
        qrsCreated.add(prefilledMessage);
        String code = "QR" + ids.incrementAndGet();
        return new Qr(code, "https://wa.me/message/" + code, "https://scontent.example.fbcdn.net/qr/" + code + ".png");
    }

    @Override
    public void deleteQr(String token, String phoneNumberId, String code) {
    }

    @Override
    public byte[] downloadImage(String url) {
        return PNG;
    }

    public SentCall lastSent() {
        return sent.get(sent.size() - 1);
    }
}
