package com.server.model;

import jakarta.persistence.*;
import lombok.*;
import java.time.Instant;

/**
 * A sign-in session that was ended by signing out: every token carrying its
 * {@code sid} stops working, on every address. Read and written with plain SQL
 * (SessionRevocations); the entity only defines the table.
 */
@Entity
@Table(name = "revoked_sessions")
@Getter @Setter
@NoArgsConstructor @AllArgsConstructor
@Builder
public class RevokedSession {

    @Id
    @Column(length = 64)
    private String sid;

    @Column(name = "revoked_at", nullable = false)
    private Instant revokedAt;

    /** When the session's last token would have expired anyway; the row is useless after it. */
    @Column(name = "expires_at", nullable = false)
    private Instant expiresAt;
}
