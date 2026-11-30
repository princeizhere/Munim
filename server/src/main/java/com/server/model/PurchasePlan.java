package com.server.model;

import jakarta.persistence.*;
import lombok.*;
import java.math.BigDecimal;
import java.time.Instant;

/**
 * Lightweight "I plan to buy this" record. Has no stock impact until it's
 * converted into a real Purchase. Single flat row per planned line — there
 * are no nested items, three planned products = three rows.
 */
@Entity
@Table(name = "purchase_plans")
@Getter @Setter
@NoArgsConstructor @AllArgsConstructor
@Builder
public class PurchasePlan {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "shop_id", nullable = false)
    private Shop shop;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "product_id", nullable = false)
    private Product product;

    /** Optional supplier preference; null = "haven't decided yet". */
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "supplier_id")
    private Supplier supplier;

    @Column(nullable = false, precision = 12, scale = 3)
    private BigDecimal quantity;

    @Column(length = 500)
    private String notes;

    @Enumerated(EnumType.STRING)
    @Column(length = 20, nullable = false)
    @Builder.Default
    private Status status = Status.PENDING;

    /** When status flipped to FULFILLED, points at the resulting Purchase. */
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "fulfilled_purchase_id")
    private Purchase fulfilledPurchase;

    @Column(name = "created_at", updatable = false)
    @Builder.Default
    private Instant createdAt = Instant.now();

    @Column(name = "fulfilled_at")
    private Instant fulfilledAt;

    @PrePersist
    protected void onCreate() {
        if (createdAt == null) createdAt = Instant.now();
    }

    public enum Status {
        /** Open / waiting to be ordered. */
        PENDING,
        /** Converted into a Purchase (fulfilledPurchase / fulfilledAt set). */
        FULFILLED,
        /** User dismissed it without ordering. */
        DISMISSED
    }
}
