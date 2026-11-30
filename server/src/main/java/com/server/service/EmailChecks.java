package com.server.service;

import com.server.exception.BadRequestException;
import com.server.model.EmailCheck;
import com.server.repository.EmailCheckRepository;
import com.server.util.Emails;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;

/**
 * The Contact us form's email check (owner, 22 Nov 2026): the visitor asks for a 6-digit code, it's
 * emailed, and only the right code gives the one-use token the form needs. So every request, and the
 * set-password email that follows it, goes to an address someone reads, and nothing bounces.
 * <p>
 * A code works for 10 minutes and for 5 wrong tries; a newer code replaces it. The token works once,
 * for 30 minutes. Sending is limited per address (a new code every 30 seconds, 5 an hour) and per
 * network (20 an hour), and an address SES already can't reach is refused at once.
 * <p>
 * With email off (local and test servers), the code comes back in the reply when
 * {@code app.email.codes-in-reply} is on, so the form can be tried there; otherwise the form says
 * codes can't be sent.
 */
@Slf4j
@Service
public class EmailChecks {

    static final int MAX_TRIES = 5;
    static final Duration CODE_LIFE = Duration.ofMinutes(10);
    static final Duration TOKEN_LIFE = Duration.ofMinutes(30);
    private static final int MAX_PER_EMAIL_PER_HOUR = 5;
    private static final int MAX_PER_NETWORK_PER_HOUR = 20;
    private static final int MAX_CHECKS_PER_NETWORK_PER_HOUR = 60;

    private final EmailCheckRepository repository;
    private final EmailService email;
    private final AccountEmails accountEmails;
    private final EmailBounces bounces;
    private final PublicRateLimiter rateLimiter;
    private final boolean codesInReply;
    /** The wait before another code for the same address (30 s; the tests, none). */
    private final long resendMs;
    private final SecureRandom random = new SecureRandom();

    public EmailChecks(EmailCheckRepository repository, EmailService email, AccountEmails accountEmails,
                       EmailBounces bounces, PublicRateLimiter rateLimiter,
                       @Value("${app.email.codes-in-reply:false}") boolean codesInReply,
                       @Value("${app.email.code-resend-ms:30000}") long resendMs) {
        this.repository = repository;
        this.email = email;
        this.accountEmails = accountEmails;
        this.bounces = bounces;
        this.rateLimiter = rateLimiter;
        this.codesInReply = codesInReply;
        this.resendMs = resendMs;
    }

    /** What sending a code gives back: the code itself only on a server whose email is off and shows codes. */
    public record Sent(String email, String code) {}

    /** Makes a new code for {@code address} and emails it. */
    @Transactional
    public Sent send(String address, String clientIp) {
        String ipHash = sha256("ip:" + (clientIp == null ? "unknown" : clientIp));
        String to = Emails.normalize(address);
        if (to == null || !to.matches("^[^\\s@]+@[^\\s@]+\\.[^\\s@]+$") || to.length() > 150) {
            throw new BadRequestException("Enter a valid email, like name@gmail.com");
        }
        if (!email.enabled() && !codesInReply) {
            throw new BadRequestException("We can't send email codes right now. Please try again later.");
        }
        if (resendMs > 0 && !rateLimiter.allow("email-code:wait:" + to, 1, resendMs)) {
            throw new BadRequestException("A code was just sent. Wait a few seconds before asking again.");
        }
        if (!rateLimiter.allow("email-code:email:" + to, MAX_PER_EMAIL_PER_HOUR, Duration.ofHours(1).toMillis())
                || !rateLimiter.allow("email-code:ip:" + ipHash, MAX_PER_NETWORK_PER_HOUR, Duration.ofHours(1).toMillis())) {
            throw new BadRequestException("Too many codes asked for. Please try again in an hour.");
        }
        if (bounces.unreachable(to)) {
            throw new BadRequestException("We can't send email to this address. Check it for mistakes, or use another email.");
        }

        Instant now = Instant.now();
        repository.deleteOlderThan(now.minus(Duration.ofDays(1)));
        String code = String.format("%06d", random.nextInt(1_000_000));
        repository.save(EmailCheck.builder()
                .email(to)
                .codeHash(sha256(to + ":" + code))
                .createdAt(now)
                .expiresAt(now.plus(CODE_LIFE))
                .build());

        if (!email.enabled()) {
            log.info("Email is off: the contact form's code is returned in the reply (app.email.codes-in-reply).");
            return new Sent(to, code);
        }
        try {
            accountEmails.sendCode(to, code);
        } catch (RuntimeException e) {
            log.warn("Email code couldn't be sent: {}", e.toString());
            throw new BadRequestException("Couldn't send the code. Check the email and try again.");
        }
        return new Sent(to, null);
    }

    /** Checks the code typed for {@code address}; right, it gives the form's one-use token. */
    @Transactional(noRollbackFor = BadRequestException.class)
    public String verify(String address, String code, String clientIp) {
        String ipHash = sha256("ip:" + (clientIp == null ? "unknown" : clientIp));
        String to = Emails.normalize(address);
        String typed = code == null ? "" : code.replaceAll("\\s", "");
        if (to == null || !typed.matches("\\d{6}")) throw new BadRequestException("Enter the 6-digit code from the email");
        if (!rateLimiter.allow("email-code:check:" + ipHash, MAX_CHECKS_PER_NETWORK_PER_HOUR, Duration.ofHours(1).toMillis())) {
            throw new BadRequestException("Too many tries. Please try again in an hour.");
        }
        List<EmailCheck> newest = repository.findNewestForUpdate(to, PageRequest.of(0, 1));
        EmailCheck check = newest.isEmpty() ? null : newest.get(0);
        Instant now = Instant.now();
        if (check == null || check.getVerifiedAt() != null) throw new BadRequestException("Ask for a code first");
        if (check.getExpiresAt().isBefore(now)) throw new BadRequestException("This code has expired. Ask for a new one.");
        if (check.getTries() >= MAX_TRIES) throw new BadRequestException("Too many wrong tries. Ask for a new code.");
        if (!MessageDigest.isEqual(check.getCodeHash().getBytes(StandardCharsets.UTF_8),
                sha256(to + ":" + typed).getBytes(StandardCharsets.UTF_8))) {
            check.setTries(check.getTries() + 1);
            int left = MAX_TRIES - check.getTries();
            throw new BadRequestException(left > 0 ? "That code isn't right. Check the email and try again."
                    : "Too many wrong tries. Ask for a new code.");
        }
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        check.setVerifiedAt(now);
        check.setTokenHash(sha256(token));
        return token;
    }

    /**
     * Uses up the token the form came with: it must be for {@code address}, verified in the last
     * 30 minutes and not used yet. Part of the form's transaction, so a form that's refused later
     * leaves the token unused.
     */
    @Transactional
    public void use(String address, String token) {
        String to = Emails.normalize(address);
        if (to == null || token == null || token.isBlank()) throw new BadRequestException("Verify your email first");
        EmailCheck check = repository.findByTokenHashForUpdate(sha256(token.trim())).orElse(null);
        Instant now = Instant.now();
        if (check == null || !to.equals(check.getEmail()) || check.getUsedAt() != null || check.getVerifiedAt() == null
                || check.getVerifiedAt().plus(TOKEN_LIFE).isBefore(now)) {
            throw new BadRequestException("Verify your email first");
        }
        check.setUsedAt(now);
    }

    private static String sha256(String s) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
