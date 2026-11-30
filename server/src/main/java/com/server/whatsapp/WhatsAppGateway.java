package com.server.whatsapp;

import java.util.List;

/**
 * The calls Munim makes to Meta's Graph API for WhatsApp. {@link GraphClient} makes them over
 * HTTP; the server tests replace it ({@code StubWhatsAppGateway}), so no test ever reaches Meta.
 * {@code token} is the firm's business token (from Embedded Signup) or, on Meta's test number,
 * the token from the app dashboard. Every call throws {@link WhatsAppException} when Meta refuses
 * or doesn't answer.
 */
public interface WhatsAppGateway {

    /** Embedded Signup's code (30 seconds to live) for the firm's business token. */
    String exchangeCode(String code);

    /** The WhatsApp accounts (WABAs) a business token was granted, from {@code debug_token}. */
    List<String> grantedWabaIds(String token);

    /** The numbers in a WhatsApp account. */
    List<PhoneNumber> phoneNumbers(String token, String wabaId);

    /** One number: its display number, name, status, quality and messaging limit. */
    PhoneNumber phoneNumber(String token, String phoneNumberId);

    /** Webhooks for this WhatsApp account come to Munim's app. */
    void subscribeApp(String token, String wabaId);

    /** No more webhooks for this WhatsApp account. */
    void unsubscribeApp(String token, String wabaId);

    /** Registers the number for the Cloud API with its 6-digit two-step PIN. At most 10 a number in 72 hours. */
    void register(String token, String phoneNumberId, String pin);

    /** A number that stays on the WhatsApp Business app (coexistence): its one-time contacts or history sync. */
    void syncBusinessApp(String token, String phoneNumberId, String syncType);

    /** The template called {@code name} in {@code language}, or null when there's none. */
    Template findTemplate(String token, String wabaId, String name, String language);

    /** A sample file for a template's media header (Resumable Upload API): its handle ("4::..."). */
    String uploadSample(String token, byte[] bytes, String fileName, String mimeType);

    /** Creates a template; Meta answers with its id, status (PENDING...) and the category it chose. */
    Template createTemplate(String token, String wabaId, TemplateRequest request);

    /** Uploads a file to the number (it can be sent for 30 days, from that number only): its media id. */
    String uploadMedia(String token, String phoneNumberId, byte[] bytes, String mimeType, String fileName);

    /**
     * A document message (free-form: only inside the 24-hour window). {@code to}: "+91XXXXXXXXXX".
     * {@code reference}: Munim's own id for the send, which Meta hands back in every status webhook
     * ({@code biz_opaque_callback_data}), so a send whose answer was lost is still recognised.
     */
    Sent sendDocument(String token, String phoneNumberId, String to, String mediaId, String fileName, String caption,
                      String reference);

    /** A template message with a document header and positional body values; {@code reference} as for {@link #sendDocument}. */
    Sent sendTemplate(String token, String phoneNumberId, String to, String template, String language,
                      String mediaId, String fileName, List<String> bodyValues, String reference);

    /** A plain text message (free-form: only inside the 24-hour window), e.g. confirming a STOP. */
    Sent sendText(String token, String phoneNumberId, String to, String body);

    /** A QR code and short link that open a chat with the number, the message filled in (PNG). */
    Qr createQr(String token, String phoneNumberId, String prefilledMessage);

    /** Deletes a QR code and short link. */
    void deleteQr(String token, String phoneNumberId, String code);

    /** The QR code's image, from Meta's CDN (https only), at most 2 MB. */
    byte[] downloadImage(String url);

    /**
     * {@code limitTier}: Meta's messaging limit (TIER_250, TIER_2K, TIER_10K, TIER_100K,
     * TIER_UNLIMITED), or null. {@code platformType}: CLOUD_API, ON_PREMISE or NOT_APPLICABLE.
     */
    record PhoneNumber(String id, String displayNumber, String verifiedName, String qualityRating,
                       String status, String nameStatus, String limitTier, String platformType) {}

    /** {@code category}: the one Meta chose (UTILITY, or MARKETING if it decided so). */
    record Template(String id, String name, String status, String category, String reason) {}

    /**
     * A utility template: a DOCUMENT header ({@code headerHandle} from {@link #uploadSample}), a body
     * with {{1}}, {{2}}... and one example value for each, a footer, and quick-reply buttons.
     */
    record TemplateRequest(String name, String language, String category, String headerHandle, String body,
                           List<String> bodyExamples, String footer, List<String> quickReplies) {}

    /** {@code messageId}: the wamid every status webhook names. {@code waId}: the customer's WhatsApp id. */
    record Sent(String messageId, String waId) {}

    record Qr(String code, String deepLink, String imageUrl) {}
}
