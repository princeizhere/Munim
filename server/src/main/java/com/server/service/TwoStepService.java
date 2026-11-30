package com.server.service;

import com.google.zxing.WriterException;
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel;
import com.google.zxing.qrcode.encoder.ByteMatrix;
import com.google.zxing.qrcode.encoder.Encoder;
import com.server.exception.BadRequestException;
import com.server.exception.ResourceNotFoundException;
import com.server.exception.TwoStepException;
import com.server.model.ActivityAction;
import com.server.model.TwoStepLogin;
import com.server.model.User;
import com.server.repository.TwoStepLoginRepository;
import com.server.repository.UserRepository;
import com.server.security.Secrets;
import com.server.security.Totp;
import com.server.util.Devices;
import com.server.whatsapp.WhatsAppSettings;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/**
 * Two-step sign-in for the Munim admin (the SUPER_ADMIN account; owners and staff sign in as before):
 * an authenticator app's 6-digit code (RFC 6238, {@link Totp}) after the password, since that account
 * can make a password link for any owner.
 * <ul>
 *   <li><b>Setting up</b> (the admin console's card): {@link #start} makes a secret (shown as a QR code
 *       and as text), {@link #confirm} turns it on once the app's first code is right and answers 10
 *       recovery codes, shown once (only their SHA-256 is kept). Until then nothing changes.</li>
 *   <li><b>Signing in</b> ({@link #signIn}): once on, the password alone is refused with
 *       {@code TWO_STEP_REQUIRED}; the app's code (one step either side of now, never one taken before)
 *       or an unused recovery code (used up) lets it through. Attempts are counted by the sign-in limits
 *       (AuthController).</li>
 *   <li><b>A recent code</b> ({@link #requireFresh}): making an owner's password link needs this session
 *       to have given a code in the last {@link #FRESH_FOR}; otherwise {@code TWO_STEP_AGAIN}, and the
 *       console asks for one ({@link #verifyAgain}). Setting up a new phone needs one too.</li>
 * </ul>
 * The secret is encrypted at rest with the app's key for secrets kept in the database
 * (WHATSAPP_TOKEN_KEY, AES-GCM, {@link WhatsAppSettings#encrypt}). Without that key it can't be set
 * up; if the key changes once it's on, the app's codes can't be checked but recovery codes still work
 * (the start-up log says so). Break-glass, with direct database access only: docs/DEPLOY.md.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class TwoStepService {

    /** How long a session's code lets it make an owner's password link. */
    static final Duration FRESH_FOR = Duration.ofMinutes(15);
    static final int RECOVERY_CODES = 10;
    /** No 0/o or 1/l/i: a recovery code is read off paper without doubt. 16 of them: about 79 bits. */
    private static final String RECOVERY_LETTERS = "23456789abcdefghjkmnpqrstuvwxyz";
    private static final int RECOVERY_LENGTH = 16;
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final String ISSUER = "Munim";

    static final String ENTER_CODE = "Enter the 6-digit code from your authenticator app.";
    static final String WRONG = "That code isn't right. Check the code in your authenticator app and try again.";
    static final String USED = "That code was just used. Wait for the next one.";
    static final String CANT_CHECK = "Codes from the app can't be checked on the server right now. Use a recovery code.";
    static final String NO_KEY = "Two-step sign-in needs WHATSAPP_TOKEN_KEY set on the server: it keeps the app's secret encrypted.";
    static final String KEY_CHANGED = "WHATSAPP_TOKEN_KEY has changed or isn't set, so codes from the app can't be checked. "
            + "Sign in with a recovery code, then set it up again.";
    static final String CODE_AGAIN = "Enter the code from your authenticator app to go on.";

    private final TwoStepLoginRepository repository;
    private final UserRepository userRepository;
    /** Holds the key for secrets kept in the database (WHATSAPP_TOKEN_KEY). */
    private final WhatsAppSettings keys;
    private final ActivityService activity;

    /** The clock codes are checked against (tests move it). */
    Clock clock = Clock.systemUTC();

    /** What the admin console's card shows. {@code problem}: why it can't be set up, or why codes can't be checked. */
    public record Status(boolean on, Instant onSince, int recoveryCodesLeft, boolean canSetUp, String problem) {}

    /** A setup started: the secret as text (in groups of four) and as a QR code (an SVG path, {@code qrSize} squares wide). */
    public record Setup(String secret, String uri, int qrSize, String qrPath) {}

    @Transactional(readOnly = true)
    public Status status(Long userId) {
        TwoStepLogin t = repository.findById(userId).orElse(null);
        boolean on = t != null && t.getSecret() != null;
        String problem = on ? (keys.decrypt(t.getSecret()) == null ? KEY_CHANGED : null)
                : keys.canEncrypt() ? null : NO_KEY;
        return new Status(on, on ? t.getEnabledAt() : null, on ? unused(t).size() : 0, keys.canEncrypt(), problem);
    }

    /**
     * Takes a sign-in's code for the account, when two-step sign-in is on for it: false when it's off
     * (nothing to check). Refused with {@code TWO_STEP_REQUIRED} when none was given or it's wrong.
     */
    @Transactional
    public boolean signIn(Long userId, String code) {
        TwoStepLogin t = repository.findByIdForUpdate(userId).filter(x -> x.getSecret() != null).orElse(null);
        if (t == null) return false;
        take(t, code);
        return true;
    }

    /** Notes that session {@code sid} has just given a code (signing in with one). */
    @Transactional
    public void verified(Long userId, String sid) {
        repository.findByIdForUpdate(userId).ifPresent(t -> {
            t.setVerifiedSid(sid);
            t.setVerifiedAt(clock.instant());
        });
    }

    /** A code given again in the console, so this session can make a password link for the next {@link #FRESH_FOR}. */
    @Transactional
    public void verifyAgain(Long userId, String sid, String code) {
        TwoStepLogin t = repository.findByIdForUpdate(userId).filter(x -> x.getSecret() != null)
                .orElseThrow(() -> new BadRequestException("Two-step sign-in isn't on."));
        if (sid == null) throw new BadRequestException("Sign out and sign in again, then try once more.");
        take(t, code);
        t.setVerifiedSid(sid);
        t.setVerifiedAt(clock.instant());
    }

    /**
     * Refuses with {@code TWO_STEP_AGAIN} unless session {@code sid} gave a code in the last
     * {@link #FRESH_FOR}. Nothing to check while two-step sign-in is off for the account.
     */
    @Transactional(readOnly = true)
    public void requireFresh(Long userId, String sid) {
        TwoStepLogin t = repository.findById(userId).orElse(null);
        if (t != null && t.getSecret() != null && !fresh(t, sid)) throw TwoStepException.again(CODE_AGAIN);
    }

    /**
     * Starts setting up (or setting up on a new phone, which needs a recent code): a new secret, kept
     * encrypted until {@link #confirm}. What's on stays on until then.
     */
    @Transactional
    public Setup start(Long userId, String sid) {
        if (!keys.canEncrypt()) throw new BadRequestException(NO_KEY);
        User user = userRepository.findById(userId).orElseThrow(() -> new ResourceNotFoundException("User not found"));
        TwoStepLogin t = repository.findByIdForUpdate(userId).orElseGet(() -> TwoStepLogin.builder().userId(userId).build());
        if (t.getSecret() != null && !fresh(t, sid)) throw TwoStepException.again(CODE_AGAIN);
        String secret = Totp.newSecret();
        t.setPendingSecret(keys.encrypt(secret));
        repository.save(t);
        String uri = Totp.uri(ISSUER, user.getEmail(), secret);
        ByteMatrix qr;
        try {
            qr = Encoder.encode(uri, ErrorCorrectionLevel.M).getMatrix();
        } catch (WriterException e) {
            throw new IllegalStateException("The QR code couldn't be made", e);
        }
        return new Setup(String.join(" ", secret.split("(?<=\\G.{4})")), uri, qr.getWidth(), svgPath(qr));
    }

    /**
     * Turns it on with the secret {@link #start} made, once the app's code for it is right, and answers
     * 10 new recovery codes (shown once; earlier ones stop working). This session counts as having
     * just given a code.
     */
    @Transactional
    public List<String> confirm(Long userId, String sid, String code) {
        TwoStepLogin t = repository.findByIdForUpdate(userId).filter(x -> x.getPendingSecret() != null)
                .orElseThrow(() -> new BadRequestException("Start again: scan the QR code first."));
        String secret = keys.decrypt(t.getPendingSecret());
        if (secret == null) throw new BadRequestException("Start again: scan a new QR code.");
        Long step = Totp.match(secret, normalize(code), nowStep(), null);
        if (step == null) throw new BadRequestException(WRONG);
        boolean newPhone = t.getSecret() != null;
        List<String> codes = new ArrayList<>();
        List<String> hashes = new ArrayList<>();
        for (int i = 0; i < RECOVERY_CODES; i++) {
            String c = recoveryCode();
            codes.add(c);
            hashes.add(Secrets.sha256Hex(normalize(c)));
        }
        Instant now = clock.instant();
        t.setSecret(t.getPendingSecret());
        t.setPendingSecret(null);
        t.setEnabledAt(now);
        t.setLastStep(step);
        t.setRecoveryCodes(String.join(",", hashes));
        t.setVerifiedSid(sid);
        t.setVerifiedAt(now);
        activity.recordForPerson(userId, ActivityAction.TWO_STEP_TURNED_ON, newPhone ? "On a new phone" : device(), List.of());
        return codes;
    }

    /** Says at start-up when two-step sign-in can't be set up, or is on but its codes can't be checked. */
    @EventListener(ApplicationReadyEvent.class)
    public void logStatus() {
        List<TwoStepLogin> on = repository.findAll().stream().filter(t -> t.getSecret() != null).toList();
        if (on.stream().anyMatch(t -> keys.decrypt(t.getSecret()) == null)) {
            log.error("[Two-step] The Munim admin's two-step sign-in is on, but its secret can't be read: WHATSAPP_TOKEN_KEY "
                    + "has changed or isn't set. Codes from the app are refused; recovery codes still work. To clear it: "
                    + "the break-glass in docs/DEPLOY.md.");
        } else if (on.isEmpty() && !keys.canEncrypt()) {
            log.warn("[Two-step] WHATSAPP_TOKEN_KEY isn't set: the Munim admin can't turn on two-step sign-in until it is "
                    + "(32 random bytes in Base64: openssl rand -base64 32).");
        } else {
            log.info("[Two-step] {}", on.isEmpty() ? "can be set up in the admin console (Overview)" : "on for the Munim admin");
        }
    }

    // ─────────────────────────────────────────────────────────── helpers ──

    /**
     * Takes a code: the app's (one step either side of now, after the last one taken) or an unused
     * recovery code, which is then used up. Refused with {@code TWO_STEP_REQUIRED} when there's none or
     * it's wrong; a wrong one is noted on the account's activity.
     */
    private void take(TwoStepLogin t, String typed) {
        String code = normalize(typed);
        if (code.isEmpty()) throw TwoStepException.required(ENTER_CODE);
        if (code.matches("\\d{6}")) {
            String secret = keys.decrypt(t.getSecret());
            if (secret == null) {
                log.error("[Two-step] User {}'s secret can't be read (WHATSAPP_TOKEN_KEY changed or isn't set)", t.getUserId());
                throw refused(t, CANT_CHECK);
            }
            long now = nowStep();
            Long step = Totp.match(secret, code, now, t.getLastStep());
            if (step == null) throw refused(t, Totp.match(secret, code, now, null) != null ? USED : WRONG);
            t.setLastStep(step);
            return;
        }
        List<String> left = unused(t);
        if (!left.remove(Secrets.sha256Hex(code))) throw refused(t, WRONG);
        t.setRecoveryCodes(String.join(",", left));
        activity.recordForPerson(t.getUserId(), ActivityAction.TWO_STEP_RECOVERY_USED,
                left.size() + " recovery code" + (left.size() == 1 ? "" : "s") + " left · " + device(), List.of());
    }

    /** A wrong code, noted on the account's activity (on its own: the refusal rolls back the rest). */
    private TwoStepException refused(TwoStepLogin t, String message) {
        activity.recordForPersonApart(t.getUserId(), ActivityAction.TWO_STEP_FAILED, device());
        return TwoStepException.required(message);
    }

    private boolean fresh(TwoStepLogin t, String sid) {
        return sid != null && sid.equals(t.getVerifiedSid()) && t.getVerifiedAt() != null
                && t.getVerifiedAt().isAfter(clock.instant().minus(FRESH_FOR));
    }

    private long nowStep() {
        return Totp.step(clock.instant().getEpochSecond());
    }

    private static List<String> unused(TwoStepLogin t) {
        String all = t.getRecoveryCodes();
        return all == null || all.isEmpty() ? new ArrayList<>() : new ArrayList<>(Arrays.asList(all.split(",")));
    }

    /** As typed, without spaces or dashes, in small letters: "123 456" and "ABCD-efgh-…" both count. */
    private static String normalize(String typed) {
        return typed == null ? "" : typed.replaceAll("[\\s-]", "").toLowerCase(Locale.ROOT);
    }

    /** "abcd-efgh-jkmn-pqrs" */
    private static String recoveryCode() {
        StringBuilder c = new StringBuilder();
        for (int i = 0; i < RECOVERY_LENGTH; i++) {
            if (i > 0 && i % 4 == 0) c.append('-');
            c.append(RECOVERY_LETTERS.charAt(RANDOM.nextInt(RECOVERY_LETTERS.length())));
        }
        return c.toString();
    }

    /** The QR code's dark squares as one SVG path, a run of squares in a row at a time (the page draws it). */
    private static String svgPath(ByteMatrix m) {
        StringBuilder d = new StringBuilder();
        for (int y = 0; y < m.getHeight(); y++) {
            for (int x = 0; x < m.getWidth(); ) {
                if (m.get(x, y) != 1) {
                    x++;
                    continue;
                }
                int from = x;
                while (x < m.getWidth() && m.get(x, y) == 1) x++;
                d.append('M').append(from).append(' ').append(y).append('h').append(x - from).append("v1h-").append(x - from).append('z');
            }
        }
        return d.toString();
    }

    private static String device() {
        String device = Devices.current();
        return device != null ? device : "Unknown device";
    }
}
