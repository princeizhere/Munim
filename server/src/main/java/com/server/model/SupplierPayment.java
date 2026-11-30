package com.server.model;

import jakarta.persistence.*;
import lombok.*;
import java.math.BigDecimal;
import java.time.Instant;

@Entity
@Table(name = "supplier_payments")
@Getter @Setter
@NoArgsConstructor @AllArgsConstructor
@Builder
public class SupplierPayment {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "supplier_id", nullable = false)
    private Supplier supplier;

    @Column(nullable = false, precision = 10, scale = 2)
    private BigDecimal amount;

    @Enumerated(EnumType.STRING)
    @Column(name = "payment_mode", nullable = false, length = 20)
    private SupplierPaymentMode paymentMode;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "paid_by", nullable = false)
    private User paidBy;

    @Column(columnDefinition = "TEXT")
    private String notes;

    /** Client id of the request that made this payment, so a retried save records it once (one per supplier). */
    @Column(name = "client_request_id", length = 64)
    private String clientRequestId;

    @Column(name = "paid_at", updatable = false)
    @Builder.Default
    private Instant paidAt = Instant.now();

    @PrePersist
    protected void onCreate() {
        if (paidAt == null) paidAt = Instant.now();
    }

    public enum SupplierPaymentMode {
        CASH, UPI, BANK_TRANSFER
    }
}
