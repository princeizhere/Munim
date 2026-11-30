package com.server.model;

import jakarta.persistence.*;
import lombok.*;
import org.hibernate.annotations.DynamicUpdate;
import java.math.BigDecimal;
import java.time.Instant;

/** Saves write only the columns that changed: a save after slow work (a password hash,
 * an upload) can't write back other columns changed meanwhile, e.g. a deactivation. */
@Entity
@DynamicUpdate
@Table(name = "shops")
@Getter @Setter
@NoArgsConstructor @AllArgsConstructor
@Builder
public class Shop {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, length = 150)
    private String name;

    @Column(columnDefinition = "TEXT")
    private String address;

    @Column(length = 15)
    private String phone;

    @Column(name = "gst_number", length = 20)
    private String gstNumber;

    /** The firm's one owner. One person can own many firms. */
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "owner_user_id", nullable = false)
    private User owner;

    @Column(name = "logo_url", length = 500)
    private String logoUrl;

    /** Terms printed at the foot of every bill (plain text, set in Settings); null for none. */
    @Column(name = "bill_terms", length = 500)
    private String billTerms;

    /**
     * The firm's web address label: it works at {@code <subdomain>.<base domain>}.
     * Unique (data.sql). Null until the Munim team sets it (admin console, 30 Oct 2026):
     * owners never choose one, and once set it never changes. A removed firm gives it up.
     */
    @Column(name = "subdomain", length = 40)
    private String subdomain;

    @Column(name = "tax_percentage", precision = 5, scale = 2)
    @Builder.Default
    private BigDecimal taxPercentage = BigDecimal.ZERO;

    @Column(length = 10)
    @Builder.Default
    private String currency = "INR";

    /** Platform access state, controlled by the SUPER_ADMIN. */
    @Enumerated(EnumType.STRING)
    @Column(length = 20)
    @Builder.Default
    private Status status = Status.ACTIVE;

    @Column(name = "created_at", updatable = false)
    @Builder.Default
    private Instant createdAt = Instant.now();

    @PrePersist
    protected void onCreate() {
        if (createdAt == null) createdAt = Instant.now();
        if (status == null) status = Status.ACTIVE;
    }

    /**
     * Whether the online catalogue is open to customers. It's at the firm's web
     * address ({@link #subdomain}); an older build's catalogue_slug column may still
     * be in the table, unused.
     */
    @Column(name = "catalogue_enabled")
    @Builder.Default
    private Boolean catalogueEnabled = false;

    /** Bills round to the nearest rupee (owner, 5 Nov 2026): on unless the owner turns it off in Settings. */
    @Column(name = "round_off_bills", nullable = false)
    @Builder.Default
    private Boolean roundOffBills = true;

    /**
     * Bills don't check stock (owner, 15 Nov 2026: "off inventory"): a product with 0 or less can be
     * billed, and its stock goes below 0. Off unless the owner turns it on in Settings.
     */
    @Column(name = "bill_without_stock", nullable = false)
    @Builder.Default
    private Boolean billWithoutStock = false;

    /**
     * When the Munim team removed the firm (Plan Expired, admin console); null for every other
     * firm, and again once it's restored. It can be restored for {@code FirmRemovals.CLEAR_AFTER} (90
     * days); then the firm, this row included, is deleted for good ({@code FirmClearing}). Firms closed
     * before they started have none and are never cleared. (The old {@code cleared_at} column, of the
     * tombstone row kept until 31 Oct 2026, is no longer read or written.)
     */
    @Column(name = "removed_at")
    private Instant removedAt;

    /**
     * PENDING: added by its owner, waiting for its first approval (only approving a
     * firm request makes it ACTIVE). SUSPENDED: blocked by the platform admin.
     * CLOSED: removed, by its owner before it started (or not paid for in time), or by the
     * Munim team ({@link #removedAt}). When adding a value, update shops_status_check in
     * data.sql too.
     */
    public enum Status { PENDING, ACTIVE, SUSPENDED, CLOSED }
}
