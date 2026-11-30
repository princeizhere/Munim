package com.server.model;

import jakarta.persistence.*;
import lombok.*;

import java.time.Instant;

/**
 * An address our email can't reach (owner, 22 Nov 2026): Amazon SES put it on the account's
 * suppression list after a hard bounce or a spam complaint, and drops anything sent to it from then
 * on. EmailBounces copies the list here so the admin console can say so next to the owner, and
 * AccountEmails checks it before sending. One row per address; the newest bounce wins.
 */
@Entity
@Table(name = "email_bounces",
        uniqueConstraints = @UniqueConstraint(name = "uk_email_bounces_email", columnNames = "email"))
@Getter @Setter
@NoArgsConstructor @AllArgsConstructor
@Builder
public class EmailBounce {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    /** Lower-case, trimmed (Emails.normalize). */
    @Column(nullable = false, length = 150)
    private String email;

    /** BOUNCE (the mailbox doesn't exist or refused it) or COMPLAINT (marked as spam). */
    @Column(nullable = false, length = 10)
    private String reason;

    /** When SES last put it on the list. */
    @Column(name = "bounced_at", nullable = false)
    private Instant bouncedAt;

    @Column(name = "noted_at", nullable = false)
    @Builder.Default
    private Instant notedAt = Instant.now();
}
