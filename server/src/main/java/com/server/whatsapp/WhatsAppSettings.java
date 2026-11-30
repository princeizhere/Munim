package com.server.whatsapp;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Set;

/**
 * Whether WhatsApp bill sending (Meta's WhatsApp Cloud API, Munim as a Tech Provider) is set up,
 * and the only holder of its secrets. Everything is off until the keys are set, like Cashfree:
 * <ul>
 *   <li><b>Live</b> ({@link #liveEnabled}): {@code WHATSAPP_APP_ID}, {@code WHATSAPP_APP_SECRET},
 *       {@code WHATSAPP_CONFIG_ID} (the Embedded Signup configuration) and {@code WHATSAPP_TOKEN_KEY}
 *       (encrypts each firm's business token at rest, AES-GCM). Owners connect their own number
 *       in Settings → WhatsApp.</li>
 *   <li><b>Test</b> ({@link #testEnabled}): {@code WHATSAPP_TEST_PHONE_NUMBER_ID},
 *       {@code WHATSAPP_TEST_WABA_ID} and {@code WHATSAPP_TEST_TOKEN}: Meta's test number from the
 *       app dashboard, used by one firm at a time, sending to the (up to 5) recipients added there.</li>
 *   <li><b>Webhook</b> ({@link #webhookEnabled}): the app secret (signatures) and
 *       {@code WHATSAPP_WEBHOOK_VERIFY_TOKEN} (Meta's verification challenge). Without it no status
 *       or customer message arrives, so bills stay "sent" and the 24-hour window never opens.</li>
 * </ul>
 * The app secret, the test token and the token key never leave this class except to sign or call
 * Meta ({@link GraphClient}); no log line or response holds them. Says at startup what's on.
 */
@Slf4j
@Component
public class WhatsAppSettings {

    private static final Set<String> LOCAL_HOSTS = Set.of("127.0.0.1", "localhost", "::1", "[::1]");
    private static final String GCM = "AES/GCM/NoPadding";
    private static final String PREFIX = "v1:";
    private static final SecureRandom RANDOM = new SecureRandom();

    private final String appId;
    private final String appSecret;
    private final String configId;
    private final String solutionId;
    private final String verifyToken;
    private final String graphVersion;
    private final String apiUrl;
    private final String testPhoneNumberId;
    private final String testWabaId;
    private final String testToken;
    /** The AES key for business tokens, or null (then no live connection can be stored). */
    private final SecretKeySpec tokenKey;
    /** Why the API address or the key was refused, or null. */
    private final String apiUrlProblem;
    private final String keyProblem;

    public WhatsAppSettings(@Value("${app.whatsapp.app-id:}") String appId,
                            @Value("${app.whatsapp.app-secret:}") String appSecret,
                            @Value("${app.whatsapp.config-id:}") String configId,
                            @Value("${app.whatsapp.solution-id:}") String solutionId,
                            @Value("${app.whatsapp.webhook-verify-token:}") String verifyToken,
                            @Value("${app.whatsapp.graph-version:v26.0}") String graphVersion,
                            @Value("${app.whatsapp.api-url:https://graph.facebook.com}") String apiUrl,
                            @Value("${app.whatsapp.token-key:}") String tokenKey,
                            @Value("${app.whatsapp.test.phone-number-id:}") String testPhoneNumberId,
                            @Value("${app.whatsapp.test.waba-id:}") String testWabaId,
                            @Value("${app.whatsapp.test.token:}") String testToken) {
        this.appId = trim(appId);
        this.appSecret = trim(appSecret);
        this.configId = trim(configId);
        this.solutionId = trim(solutionId);
        this.verifyToken = trim(verifyToken);
        String version = trim(graphVersion);
        this.graphVersion = version.isEmpty() ? "v26.0" : version;
        String url = trim(apiUrl);
        this.apiUrl = url.endsWith("/") ? url.substring(0, url.length() - 1) : url;
        this.apiUrlProblem = checkApiUrl(this.apiUrl);
        this.testPhoneNumberId = trim(testPhoneNumberId);
        this.testWabaId = trim(testWabaId);
        this.testToken = trim(testToken);
        String key = trim(tokenKey);
        SecretKeySpec spec = null;
        String problem = null;
        if (!key.isEmpty()) {
            byte[] raw = decodeKey(key);
            if (raw == null) problem = "WHATSAPP_TOKEN_KEY is too short: use 32 random bytes in Base64 (openssl rand -base64 32)";
            else spec = new SecretKeySpec(raw, "AES");
        }
        this.tokenKey = spec;
        this.keyProblem = problem;
    }

    // ─────────────────────────────────────────────────────────── what's on ──

    /** Owners can connect their own number with Embedded Signup. */
    public boolean liveEnabled() {
        return !appId.isEmpty() && !appSecret.isEmpty() && !configId.isEmpty() && tokenKey != null && apiUrlProblem == null;
    }

    /** One firm can use Meta's test number. */
    public boolean testEnabled() {
        return !testPhoneNumberId.isEmpty() && !testWabaId.isEmpty() && !testToken.isEmpty() && apiUrlProblem == null;
    }

    /** Anything at all: live connections or the test number. */
    public boolean enabled() {
        return liveEnabled() || testEnabled();
    }

    /** Webhooks can be checked (they're refused otherwise). */
    public boolean webhookEnabled() {
        return !appSecret.isEmpty() && !verifyToken.isEmpty();
    }

    /** "live", "test", "live and test", or null when off. */
    public String mode() {
        if (liveEnabled() && testEnabled()) return "live and test";
        if (liveEnabled()) return "live";
        if (testEnabled()) return "test";
        return null;
    }

    /** The app id the browser's Facebook SDK opens with; null when live connections are off. */
    public String appId() {
        return liveEnabled() ? appId : null;
    }

    /** The Embedded Signup configuration id; null when live connections are off. */
    public String configId() {
        return liveEnabled() ? configId : null;
    }

    /** A multi-partner solution id for Embedded Signup's extras (a partner's credit line, later); null when unset. */
    public String solutionId() {
        return liveEnabled() && !solutionId.isEmpty() ? solutionId : null;
    }

    public String graphVersion() {
        return graphVersion;
    }

    public String testPhoneNumberId() {
        return testEnabled() ? testPhoneNumberId : null;
    }

    public String testWabaId() {
        return testEnabled() ? testWabaId : null;
    }

    /** Meta's own API (https://graph.facebook.com), not a local stand-in. */
    public boolean realApi() {
        return apiUrl.startsWith("https://graph.facebook.com");
    }

    /** {@code https://graph.facebook.com/v26.0} */
    String apiBase() {
        return apiUrl + "/" + graphVersion;
    }

    String apiUrl() {
        return apiUrl;
    }

    String rawAppId() {
        return appId;
    }

    String appSecret() {
        return appSecret;
    }

    /** Meta's test number's token, only to call Meta with ({@code WhatsAppAccounts#token}); null when test mode is off. */
    public String testToken() {
        return testEnabled() ? testToken : null;
    }

    // ─────────────────────────────────────────────────────────── webhooks ──

    /** Meta's GET challenge: the verify token it sends matches ours (constant time). */
    public boolean verifyChallenge(String token) {
        return webhookEnabled() && token != null
                && MessageDigest.isEqual(verifyToken.getBytes(StandardCharsets.UTF_8), token.getBytes(StandardCharsets.UTF_8));
    }

    /** {@code X-Hub-Signature-256: sha256=<hex>}: HMAC-SHA256 of the raw body with the app secret. */
    public boolean verifySignature(byte[] body, String header) {
        if (!webhookEnabled() || body == null || header == null) return false;
        String value = header.trim();
        if (!value.regionMatches(true, 0, "sha256=", 0, 7)) return false;
        byte[] given;
        try {
            given = HexFormat.of().parseHex(value.substring(7).trim().toLowerCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            return false;
        }
        return MessageDigest.isEqual(hmac(appSecret.getBytes(StandardCharsets.UTF_8), body), given);
    }

    /** The signature header Meta would send for {@code body} (for the server tests). */
    public String sign(byte[] body) {
        return "sha256=" + HexFormat.of().formatHex(hmac(appSecret.getBytes(StandardCharsets.UTF_8), body));
    }

    // ────────────────────────────────────────────────────────── encryption ──

    /** Whether a business token can be stored (WHATSAPP_TOKEN_KEY is set and usable). */
    public boolean canEncrypt() {
        return tokenKey != null;
    }

    /** AES-GCM with a fresh 12-byte IV: "v1:" + Base64(iv | ciphertext | tag). */
    public String encrypt(String plain) {
        if (plain == null) return null;
        if (tokenKey == null) throw new IllegalStateException("WHATSAPP_TOKEN_KEY isn't set");
        try {
            byte[] iv = new byte[12];
            RANDOM.nextBytes(iv);
            Cipher cipher = Cipher.getInstance(GCM);
            cipher.init(Cipher.ENCRYPT_MODE, tokenKey, new GCMParameterSpec(128, iv));
            byte[] sealed = cipher.doFinal(plain.getBytes(StandardCharsets.UTF_8));
            return PREFIX + Base64.getEncoder().encodeToString(ByteBuffer.allocate(iv.length + sealed.length).put(iv).put(sealed).array());
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Couldn't encrypt", e);
        }
    }

    /** The plain value of {@link #encrypt}'s output; null when it can't be read (another key, damaged). */
    public String decrypt(String stored) {
        if (stored == null || tokenKey == null || !stored.startsWith(PREFIX)) return null;
        try {
            byte[] all = Base64.getDecoder().decode(stored.substring(PREFIX.length()));
            if (all.length < 13) return null;
            Cipher cipher = Cipher.getInstance(GCM);
            cipher.init(Cipher.DECRYPT_MODE, tokenKey, new GCMParameterSpec(128, all, 0, 12));
            return new String(cipher.doFinal(all, 12, all.length - 12), StandardCharsets.UTF_8);
        } catch (GeneralSecurityException | IllegalArgumentException e) {
            log.warn("[WhatsApp] a stored token couldn't be read (WHATSAPP_TOKEN_KEY changed?)");
            return null;
        }
    }

    @EventListener(ApplicationReadyEvent.class)
    public void logStatus() {
        if (apiUrlProblem != null) {
            log.error("[WhatsApp] off: {}", apiUrlProblem);
            return;
        }
        if (keyProblem != null) log.error("[WhatsApp] {}", keyProblem);
        if (testEnabled() && appId.isEmpty()) {
            log.warn("[WhatsApp] Meta's test number is on without WHATSAPP_APP_ID: the bill template can't be made until it's set.");
        }
        if (!enabled()) {
            boolean someLive = !appId.isEmpty() || !appSecret.isEmpty() || !configId.isEmpty();
            log.info("[WhatsApp] off: {} Bills are shared from the trader's own phone, as before.",
                    someLive ? "live needs WHATSAPP_APP_ID, WHATSAPP_APP_SECRET, WHATSAPP_CONFIG_ID and WHATSAPP_TOKEN_KEY;"
                            + " test needs WHATSAPP_TEST_PHONE_NUMBER_ID, WHATSAPP_TEST_WABA_ID and WHATSAPP_TEST_TOKEN."
                            : "no WhatsApp keys are set.");
            return;
        }
        log.info("[WhatsApp] on, {} mode (app {}, Graph API {}). Live connections: {}. Meta's test number: {}. Webhooks: {}.{}",
                mode(), appId.isEmpty() ? "not set" : masked(appId), graphVersion,
                liveEnabled() ? "on" : "off (needs WHATSAPP_APP_ID, WHATSAPP_APP_SECRET, WHATSAPP_CONFIG_ID and WHATSAPP_TOKEN_KEY)",
                testEnabled() ? "on (number id " + masked(testPhoneNumberId) + ")" : "off",
                webhookEnabled() ? "on" : "off (needs WHATSAPP_APP_SECRET and WHATSAPP_WEBHOOK_VERIFY_TOKEN: no delivery statuses, no customer messages)",
                realApi() ? "" : " API: " + apiUrl + " (a local stand-in, for tests only).");
    }

    // ───────────────────────────────────────────────────────────── helpers ──

    private static byte[] decodeKey(String key) {
        try {
            byte[] raw = Base64.getDecoder().decode(key);
            if (raw.length == 32) return raw;
        } catch (IllegalArgumentException e) {
            // not Base64: a passphrase
        }
        if (key.length() < 24) return null;
        try {
            return MessageDigest.getInstance("SHA-256").digest(key.getBytes(StandardCharsets.UTF_8));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String checkApiUrl(String url) {
        try {
            URI uri = URI.create(url);
            if ("https".equals(uri.getScheme()) && uri.getHost() != null) return null;
            if ("http".equals(uri.getScheme()) && uri.getHost() != null && LOCAL_HOSTS.contains(uri.getHost())) return null;
        } catch (IllegalArgumentException e) {
            // falls through
        }
        return "WHATSAPP_API_URL must be an https address (or one on this machine, for tests): " + url;
    }

    static byte[] hmac(byte[] key, byte[] data) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key, "HmacSHA256"));
            return mac.doFinal(data);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("HmacSHA256 isn't available", e);
        }
    }

    /** "1234567890123" → "1234…": enough to tell ids apart in the log. */
    private static String masked(String id) {
        return id.length() <= 4 ? id : id.substring(0, 4) + "…";
    }

    private static String trim(String v) {
        return v == null ? "" : v.trim();
    }
}
