package com.server.model;

import jakarta.persistence.*;
import lombok.*;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

@Entity
@Table(name = "purchases")
@Getter @Setter
@NoArgsConstructor @AllArgsConstructor
@Builder
public class Purchase {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "supplier_id", nullable = false)
    private Supplier supplier;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "shop_id", nullable = false)
    private Shop shop;

    /** Warehouse the goods were received into (null on purchases made before warehouses). */
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "warehouse_id")
    private Warehouse warehouse;

    /** Client id of the save that created this purchase; makes retried saves idempotent. */
    @Column(name = "client_request_id", length = 64)
    private String clientRequestId;

    /**
     * Human-readable PO number, e.g. "PUR-2024-0001". Made from the purchase's id (PurchaseService),
     * so it can't repeat: no unique index of its own (31 Oct 2026).
     */
    @Column(name = "purchase_number", length = 32)
    private String purchaseNumber;

    /** The supplier's own invoice / bill reference printed on the paper bill. */
    @Column(name = "supplier_reference", length = 64)
    private String supplierReference;

    @Enumerated(EnumType.STRING)
    @Column(length = 20, nullable = false)
    @Builder.Default
    private Status status = Status.RECEIVED;

    public enum PaymentMode {
        CASH, UPI, BANK
    }

    public enum Status {
        /** Stock has already been received and added to inventory. */
        RECEIVED,
        /** User cancelled — stock and supplier-due reversed. */
        CANCELLED
    }

    @Column(name = "total_amount", nullable = false, precision = 12, scale = 2)
    private BigDecimal totalAmount;

    @Column(name = "paid_amount", precision = 12, scale = 2)
    @Builder.Default
    private BigDecimal paidAmount = BigDecimal.ZERO;

    @Column(name = "due_amount", precision = 12, scale = 2)
    @Builder.Default
    private BigDecimal dueAmount = BigDecimal.ZERO;

    /**
     * What was paid when the purchase was made. {@code paidAmount} also grows when
     * later supplier payments are applied to this purchase; this stays as it was.
     */
    /**
     * The bill's charges beyond its lines (13 Nov 2026): carting, tax, round-off; negative for a
     * discount on the whole bill. In {@link #totalAmount}, so the supplier's due is the bill's
     * grand total. Null when none (and on older purchases).
     */
    @Column(name = "other_charges", precision = 12, scale = 2)
    private BigDecimal otherCharges;

    @Column(name = "paid_at_purchase", precision = 12, scale = 2)
    private BigDecimal paidAtPurchase;

    /** How the amount paid at purchase was paid; null when nothing was paid or it wasn't recorded. */
    @Enumerated(EnumType.STRING)
    @Column(name = "payment_mode", length = 20)
    private PaymentMode paymentMode;

    @Column(name = "bill_image_url", length = 500)
    private String billImageUrl;

    @Column(columnDefinition = "TEXT")
    private String notes;

    @Column(name = "purchased_at", updatable = false)
    @Builder.Default
    private Instant purchasedAt = Instant.now();

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "created_by", nullable = false)
    private User createdBy;

    @OneToMany(mappedBy = "purchase", cascade = CascadeType.ALL, orphanRemoval = true)
    @Builder.Default
    private List<PurchaseItem> items = new ArrayList<>();

    @PrePersist
    protected void onCreate() {
        if (purchasedAt == null) purchasedAt = Instant.now();
    }
}
