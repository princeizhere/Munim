package com.server.model;

import jakarta.persistence.*;
import lombok.*;

import java.time.Instant;

/**
 * A 6-digit code emailed to prove an address is the visitor's before the Contact us form is sent
 * (owner, 22 Nov 2026: no request, and so no account email, goes to an address nobody reads). Only
 * hashes are kept: the code's (with the address) and, once it's right, the one-use token the form
 * sends back. The newest code for an address is the only one that counts.
 */
@Entity
@Table(name = "email_checks",
        uniqueConstraints = @UniqueConstraint(name = "uk_email_checks_token_hash", columnNames = "token_hash"))
@Getter @Setter
@NoArgsConstructor @AllArgsConstructor
@Builder
public class EmailCheck {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    /** Lower-case, trimmed (Emails.normalize). */
    @Column(nullable = false, length = 150)
    private String email;

    /** Hex SHA-256 of the address and the code. */
    @Column(name = "code_hash", nullable = false, length = 64)
    private String codeHash;

    /** Wrong codes typed for it; at {@code EmailChecks.MAX_TRIES} it stops working. */
    @Column(nullable = false)
    @Builder.Default
    private Integer tries = 0;

    @Column(name = "created_at", nullable = false, updatable = false)
    @Builder.Default
    private Instant createdAt = Instant.now();

    @Column(name = "expires_at", nullable = false)
    private Instant expiresAt;

    /** When the right code was typed. */
    @Column(name = "verified_at")
    private Instant verifiedAt;

    /** Hex SHA-256 of the token given back for the form, once verified. */
    @Column(name = "token_hash", length = 64)
    private String tokenHash;

    /** When a form was sent with the token (it works once). */
    @Column(name = "used_at")
    private Instant usedAt;
}
