package com.server.model;

import jakarta.persistence.*;
import lombok.*;
import java.time.Instant;

/**
 * The Munim admin's two-step sign-in (TwoStepService): an authenticator app's secret, so signing in
 * also needs the app's 6-digit code (or a recovery code). One row per account that set it up; no row,
 * or no {@code secret}, means it's off and signing in is as before. Its own table, not columns on
 * users, so no save of a whole User read earlier can undo a code just taken.
 * <p>
 * Break-glass (lost phone and recovery codes): delete the row with direct database access
 * (docs/DEPLOY.md). No API turns it off.
 */
@Entity
@Table(name = "two_step_logins")
@Getter @Setter
@NoArgsConstructor @AllArgsConstructor
@Builder
public class TwoStepLogin {

    /** A plain id: the person is loaded only when needed. */
    @Id
    @Column(name = "user_id")
    private Long userId;

    /** The authenticator's secret, encrypted (WHATSAPP_TOKEN_KEY, AES-GCM); null while it's off. */
    @Column(length = 200)
    private String secret;

    /** A setup started but not yet confirmed with a code (a first setup, or a new phone), encrypted. */
    @Column(name = "pending_secret", length = 200)
    private String pendingSecret;

    /** When it was turned on (or last set up on a new phone). */
    @Column(name = "enabled_at")
    private Instant enabledAt;

    /** The time step of the last code taken: a code is never taken twice. */
    @Column(name = "last_step")
    private Long lastStep;

    /** The recovery codes not used yet: each one's SHA-256, comma separated. Each works once. */
    @Column(name = "recovery_codes", length = 700)
    private String recoveryCodes;

    /** The sign-in session that last gave a code, and when: making an owner's password link needs it recent. */
    @Column(name = "verified_sid", length = 64)
    private String verifiedSid;

    @Column(name = "verified_at")
    private Instant verifiedAt;
}
