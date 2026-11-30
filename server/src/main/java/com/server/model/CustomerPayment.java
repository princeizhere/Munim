package com.server.model;

import jakarta.persistence.*;
import lombok.*;
import java.math.BigDecimal;
import java.time.Instant;

@Entity
@Table(name = "customer_payments")
@Getter @Setter
@NoArgsConstructor @AllArgsConstructor
@Builder
public class CustomerPayment {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "customer_id", nullable = false)
    private Customer customer;

    @Column(nullable = false, precision = 10, scale = 2)
    private BigDecimal amount;

    @Enumerated(EnumType.STRING)
    @Column(name = "payment_mode", nullable = false, length = 20)
    private Payment.PaymentMode paymentMode;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "received_by", nullable = false)
    private User receivedBy;

    @Column(columnDefinition = "TEXT")
    private String notes;

    /** Client id of the request that took this payment, so a retried save records it once (one per customer). */
    @Column(name = "client_request_id", length = 64)
    private String clientRequestId;

    /**
     * How it was entered: as a lump sum (cleared the oldest bills and opening dues first) or bill
     * by bill (paid one bill or opening due). Payments from before 27 Oct 2026 were all lump sums
     * (data.sql fills them in).
     */
    @Enumerated(EnumType.STRING)
    @Column(length = 20)
    @Builder.Default
    private Allocation allocation = Allocation.LUMP_SUM;

    /**
     * The customer's advance in it: the part on no bill, opening due or older balance. Only money that
     * came off a bill moved to another customer, deleted or cancelled (1 Nov 2026) can be left so, when the
     * customer had nothing else to pay; their next dues take it, oldest payment first
     * (CustomerPaymentShares#useAdvance). While any is left their balance is below zero.
     */
    @Column(nullable = false, precision = 10, scale = 2)
    @Builder.Default
    private BigDecimal unapplied = BigDecimal.ZERO;

    @Column(name = "paid_at", updatable = false)
    @Builder.Default
    private Instant paidAt = Instant.now();

    @PrePersist
    protected void onCreate() {
        if (paidAt == null) paidAt = Instant.now();
    }

    public enum Allocation {
        LUMP_SUM, BILL_BY_BILL
    }
}
