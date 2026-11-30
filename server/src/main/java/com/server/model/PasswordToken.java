package com.server.model;

import jakarta.persistence.*;
import lombok.*;
import java.time.Instant;

/**
 * A one-time link for choosing a password: an invite for a new owner, or a
 * reset. Only a SHA-256 hash of the token is stored; the token itself exists
 * only in the link. It works once and expires.
 */
@Entity
@Table(name = "password_tokens")
@Getter @Setter
@NoArgsConstructor @AllArgsConstructor
@Builder
public class PasswordToken {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "user_id", nullable = false)
    private User user;

    /** Hex SHA-256 of the token. */
    @Column(name = "token_hash", nullable = false, length = 64, unique = true)
    private String tokenHash;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 10)
    private Purpose purpose;

    @Column(name = "expires_at", nullable = false)
    private Instant expiresAt;

    @Column(name = "used_at")
    private Instant usedAt;

    @Column(name = "created_at", nullable = false, updatable = false)
    @Builder.Default
    private Instant createdAt = Instant.now();

    /** Who made the link (the platform admin or an owner). */
    @Column(name = "created_by")
    private Long createdBy;

    /** INVITE: first password for a new account. RESET: a forgotten password. */
    public enum Purpose { INVITE, RESET }
}
