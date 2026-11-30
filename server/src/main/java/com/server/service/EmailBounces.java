package com.server.service;

import com.server.model.EmailBounce;
import com.server.repository.EmailBounceRepository;
import com.server.util.Emails;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Addresses our email can't reach (owner, 22 Nov 2026: "get told when an account email bounces").
 * Amazon SES keeps them on the account's suppression list after a hard bounce or a spam complaint,
 * and silently drops anything sent to them later. Every 10 minutes the new ones are copied into
 * email_bounces; an address is also checked with SES right before an email goes to it. The admin
 * console shows "Email bounced" next to an owner whose address is here, and the set-password email
 * isn't "sent" to it: the console says it can't be emailed, and to send the link on WhatsApp.
 * <p>
 * Read-only on SES: the role may list and look up the suppression list (munim-prod.yaml), nothing more.
 */
@Slf4j
@Service
public class EmailBounces {

    /** How far back the first look goes after a start (SES keeps an address on the list until it's removed). */
    private static final Duration FIRST_LOOK = Duration.ofDays(30);

    private final EmailService email;
    private final EmailBounceRepository repository;
    /** Where the last look ended; each server keeps its own (the copy is the same either way). */
    private volatile Instant lookedUntil;

    @PersistenceContext
    private EntityManager entityManager;

    public EmailBounces(EmailService email, EmailBounceRepository repository) {
        this.email = email;
        this.repository = repository;
    }

    /** Copies what SES added to its suppression list since the last look. */
    @Scheduled(fixedDelayString = "${app.email.bounce-sweep-ms:600000}", initialDelayString = "${app.email.bounce-first-sweep-ms:60000}")
    @Transactional
    public void sweep() {
        if (!email.enabled()) return;
        Instant now = Instant.now();
        Instant since = lookedUntil != null ? lookedUntil.minus(Duration.ofMinutes(5)) : now.minus(FIRST_LOOK);
        try {
            List<EmailService.Suppressed> found = email.suppressedSince(since);
            found.forEach(this::record);
            if (!found.isEmpty()) log.info("Email bounces: {} address(es) SES can't reach", found.size());
            lookedUntil = now;
        } catch (RuntimeException e) {
            log.warn("Couldn't read SES's suppression list: {}", e.toString());
        }
    }

    /**
     * Whether email to {@code address} would be dropped: already noted here, or SES says so now
     * (then it's noted too). False when SES can't be asked: the email goes and the next sweep catches it.
     */
    @Transactional
    public boolean unreachable(String address) {
        String to = Emails.normalize(address);
        if (to == null || to.isBlank()) return false;
        if (repository.findByEmail(to).isPresent()) return true;
        return email.suppressed(to).map(s -> {
            record(s);
            return true;
        }).orElse(false);
    }

    /** The bounces noted for these addresses, by address (lower-case). */
    @Transactional(readOnly = true)
    public Map<String, EmailBounce> forEmails(Collection<String> addresses) {
        Set<String> wanted = addresses.stream().filter(Objects::nonNull).map(Emails::normalize).collect(Collectors.toSet());
        if (wanted.isEmpty()) return Map.of();
        return repository.findByEmails(wanted).stream().collect(Collectors.toMap(EmailBounce::getEmail, Function.identity()));
    }

    /** Notes one address (or moves its date on); two servers noting it at once both end with one row. */
    @Transactional
    public void record(EmailService.Suppressed s) {
        String to = Emails.normalize(s.email());
        if (to == null || to.isBlank()) return;
        String reason = "COMPLAINT".equalsIgnoreCase(s.reason()) ? "COMPLAINT" : "BOUNCE";
        Instant at = s.at() != null ? s.at() : Instant.now();
        entityManager.createNativeQuery("""
                INSERT INTO email_bounces (email, reason, bounced_at, noted_at) VALUES (:email, :reason, :at, now())
                ON CONFLICT (email) DO UPDATE SET reason = EXCLUDED.reason, bounced_at = EXCLUDED.bounced_at, noted_at = now()
                 WHERE email_bounces.bounced_at < EXCLUDED.bounced_at""")
                .setParameter("email", to).setParameter("reason", reason).setParameter("at", at)
                .executeUpdate();
    }
}
