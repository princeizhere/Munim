package com.server.model;

import jakarta.persistence.*;
import lombok.*;
import org.hibernate.annotations.DynamicUpdate;
import java.time.Instant;

/** Saves write only the columns that changed: a save after slow work (a password hash,
 * an upload) can't write back other columns changed meanwhile, e.g. a deactivation. */
@Entity
@DynamicUpdate
@Table(name = "users")
@Getter @Setter
@NoArgsConstructor @AllArgsConstructor
@Builder
public class User {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, length = 100)
    private String name;

    @Column(nullable = false, unique = true, length = 150)
    private String email;

    @Column(name = "password_hash", nullable = false)
    private String passwordHash;

    @Column(length = 15)
    private String phone;

    /** Public URL of the profile photo in Supabase Storage, or null. */
    @Column(name = "avatar_url", length = 500)
    private String avatarUrl;

    /**
     * SUPER_ADMIN for the platform admin. Anyone else's access lives in {@code shops.owner_user_id}
     * and {@code shop_members}: for them this only says what they were made as (OWNER, or their first
     * firm's role), and nothing reads it.
     */
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private Role role;

    /** The owner a staff member works for; null for owners and the platform admin. */
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "owner_id")
    private User owner;

    /** The last firm the person opened; with firm web addresses it's the one offered first. */
    @Column(name = "last_shop_id")
    private Long lastShopId;

    @Column(name = "is_active")
    @Builder.Default
    private Boolean isActive = true;

    /** When the person last signed in; null until their first sign-in. */
    @Column(name = "last_login_at")
    private Instant lastLoginAt;

    /**
     * Sign-in tokens issued before this are signed out: set when the password is changed
     * or reset, so a stolen cookie stops working (see SessionRevocations#endAllSessions).
     * A whole second, as a token's issue time is. Null = every token counts.
     */
    @Column(name = "sessions_valid_from")
    private Instant sessionsValidFrom;

    @Column(name = "created_at", updatable = false)
    @Builder.Default
    private Instant createdAt = Instant.now();

    @Column(name = "updated_at")
    @Builder.Default
    private Instant updatedAt = Instant.now();

    @PrePersist
    protected void onCreate() {
        if (createdAt == null) createdAt = Instant.now();
        if (updatedAt == null) updatedAt = Instant.now();
    }

    @PreUpdate
    protected void onUpdate() {
        updatedAt = Instant.now();
    }

    public enum Role {
        /**
         * Platform super admin — owns the whole SaaS, not tied to any shop
         * (owns none and is in none). Sees only the cross-merchant admin console.
         */
        SUPER_ADMIN,
        /** Shop owner — full access within a shop, including staff & settings. */
        OWNER,
        /** Admin — all operations except dashboard, settings, staff & product/supplier edits. */
        MANAGER,
        /** Billing, bills & read-only stock/customer lookup. */
        CASHIER,
        /** Stock & purchases; catalog and suppliers read-only. */
        INVENTORY_MANAGER,
        /** Finance — dues and payments. */
        ACCOUNTANT,
        /** One of the owner's own roles (owner, 16 Nov 2026): a name and the permissions they ticked ({@link StaffRole}). */
        CUSTOM
    }
}
