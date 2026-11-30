package com.server.service;

import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import software.amazon.awssdk.core.client.config.ClientOverrideConfiguration;
import software.amazon.awssdk.http.urlconnection.UrlConnectionHttpClient;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.sesv2.SesV2Client;
import software.amazon.awssdk.services.sesv2.model.GetSuppressedDestinationRequest;
import software.amazon.awssdk.services.sesv2.model.ListSuppressedDestinationsRequest;
import software.amazon.awssdk.services.sesv2.model.ListSuppressedDestinationsResponse;
import software.amazon.awssdk.services.sesv2.model.NotFoundException;
import software.amazon.awssdk.services.sesv2.model.SendEmailRequest;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Sends one email through Amazon SES (v2), as {@code app.email.from}. Off when that is empty
 * (local and test servers never email anyone): callers check {@link #enabled()} and show the
 * owner's link to send by hand instead. Credentials come from the default AWS chain, which on
 * the server is its instance role (allowed to send only as our no-reply address); no keys.
 */
@Slf4j
@Service
public class EmailService {

    private final String from;
    private final String fromName;
    private final String region;
    private volatile SesV2Client client;

    public EmailService(@Value("${app.email.from:}") String from,
                        @Value("${app.email.from-name:Munim}") String fromName,
                        @Value("${app.email.ses-region:ap-south-1}") String region) {
        this.from = from == null ? "" : from.trim();
        this.fromName = fromName == null ? "" : fromName.trim();
        this.region = region;
        if (this.from.isEmpty()) log.info("Email is off: EMAIL_FROM is not set, so account emails aren't sent.");
    }

    public boolean enabled() {
        return !from.isEmpty();
    }

    /** Sends a plain-text and HTML email to one address. Throws when SES refuses it. */
    public void send(String to, String subject, String text, String html) {
        if (!enabled()) throw new IllegalStateException("Email is off (EMAIL_FROM is not set)");
        String sender = fromName.isEmpty() ? from : fromName + " <" + from + ">";
        client().sendEmail(SendEmailRequest.builder()
                .fromEmailAddress(sender)
                .destination(d -> d.toAddresses(to))
                .content(c -> c.simple(m -> m
                        .subject(s -> s.data(subject).charset("UTF-8"))
                        .body(b -> b.text(t -> t.data(text).charset("UTF-8"))
                                .html(h -> h.data(html).charset("UTF-8")))))
                .build());
    }

    /** An address on SES's suppression list: SES drops anything sent to it (a hard bounce or a spam complaint). */
    public record Suppressed(String email, String reason, Instant at) {}

    /**
     * Whether SES would drop an email to {@code to} (owner, 22 Nov 2026: say so instead of "emailed").
     * Empty when it wouldn't, when email is off, or when SES can't be asked (sending goes ahead then).
     */
    public Optional<Suppressed> suppressed(String to) {
        if (!enabled() || to == null || to.isBlank()) return Optional.empty();
        try {
            var d = client().getSuppressedDestination(GetSuppressedDestinationRequest.builder().emailAddress(to).build())
                    .suppressedDestination();
            return Optional.of(new Suppressed(d.emailAddress(), d.reasonAsString(), d.lastUpdateTime()));
        } catch (NotFoundException e) {
            return Optional.empty();
        } catch (RuntimeException e) {
            log.warn("Couldn't check SES's suppression list: {}", e.toString());
            return Optional.empty();
        }
    }

    /** The addresses SES added to its suppression list since {@code since}. Throws when SES can't be asked. */
    public List<Suppressed> suppressedSince(Instant since) {
        List<Suppressed> out = new ArrayList<>();
        if (!enabled()) return out;
        String next = null;
        do {
            ListSuppressedDestinationsResponse page = client().listSuppressedDestinations(ListSuppressedDestinationsRequest.builder()
                    .startDate(since).pageSize(100).nextToken(next).build());
            page.suppressedDestinationSummaries().forEach(d ->
                    out.add(new Suppressed(d.emailAddress(), d.reasonAsString(), d.lastUpdateTime())));
            next = page.nextToken();
        } while (next != null && out.size() < 5_000);
        return out;
    }

    private SesV2Client client() {
        SesV2Client c = client;
        if (c == null) {
            synchronized (this) {
                c = client;
                if (c == null) {
                    c = SesV2Client.builder()
                            .region(Region.of(region))
                            .httpClient(UrlConnectionHttpClient.create())
                            .overrideConfiguration(ClientOverrideConfiguration.builder()
                                    .apiCallTimeout(Duration.ofSeconds(10)).build())
                            .build();
                    client = c;
                }
            }
        }
        return c;
    }

    @PreDestroy
    void close() {
        SesV2Client c = client;
        if (c != null) c.close();
    }
}
