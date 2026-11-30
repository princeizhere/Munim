package com.server.model;

import jakarta.persistence.*;
import lombok.*;
import java.math.BigDecimal;
import java.time.Instant;

@Entity
@Table(name = "payments")
@Getter @Setter
@NoArgsConstructor @AllArgsConstructor
@Builder
public class Payment {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "bill_id", nullable = false)
    private Bill bill;

    /**
     * The bill's firm, kept on the payment so a firm's payments in a period (the day book) are found
     * through one index, not through every firm's bills (31 Oct 2026). Taken from the bill when saved;
     * data.sql fills it for older payments and for any row saved without it.
     */
    @Column(name = "shop_id")
    private Long shopId;

    @Column(nullable = false, precision = 10, scale = 2)
    private BigDecimal amount;

    @Enumerated(EnumType.STRING)
    @Column(name = "payment_mode", nullable = false, length = 20)
    private PaymentMode paymentMode;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "received_by", nullable = false)
    private User receivedBy;

    @Column(columnDefinition = "TEXT")
    private String notes;

    /**
     * Set when this is the share of a payment taken on the Customers page that was
     * applied to this bill (oldest bills first). The money itself is that customer
     * payment; this row only records which bill it paid off.
     */
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "customer_payment_id")
    private CustomerPayment customerPayment;

    /** Client id of the request that took this payment, so a retried save records it once (one per bill). */
    @Column(name = "client_request_id", length = 64)
    private String clientRequestId;

    @Column(name = "paid_at", updatable = false)
    @Builder.Default
    private Instant paidAt = Instant.now();

    @PrePersist
    protected void onCreate() {
        if (paidAt == null) paidAt = Instant.now();
        if (shopId == null && bill != null && bill.getShop() != null) shopId = bill.getShop().getId();
    }

    public enum PaymentMode {
        CASH, UPI, CARD
    }
}
