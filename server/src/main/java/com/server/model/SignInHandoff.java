package com.server.model;

import jakarta.persistence.*;
import lombok.*;
import java.time.Instant;

/**
 * A one-time code that carries a sign-in from the base address to another of the
 * app's addresses (a firm's, the app's, the admin console's), when the session cookie can't be
 * shared between them. Only a SHA-256 hash of the code is stored; it works once, on
 * the one host it was made for, for a minute.
 */
@Entity
@Table(name = "sign_in_handoffs")
@Getter @Setter
@NoArgsConstructor @AllArgsConstructor
@Builder
public class SignInHandoff {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    /** Hex SHA-256 of the code. */
    @Column(name = "code_hash", nullable = false, length = 64, unique = true)
    private String codeHash;

    /** A plain id: the person is loaded only when the code is used. */
    @Column(name = "user_id", nullable = false)
    private Long userId;

    /** The issuing session's id, so signing out ends the new address's session too. */
    @Column(length = 64)
    private String sid;

    /**
     * When the token that asked for the code was issued: after a password change the
     * code is refused, as that token is (users.sessions_valid_from).
     */
    @Column(name = "token_issued_at")
    private Instant tokenIssuedAt;

    /** The bare target hostname: lowercase, no port. */
    @Column(nullable = false, length = 253)
    private String host;

    @Column(name = "expires_at", nullable = false)
    private Instant expiresAt;

    @Column(name = "used_at")
    private Instant usedAt;
}
