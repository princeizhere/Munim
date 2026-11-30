package com.server.model;

import jakarta.persistence.*;
import lombok.*;
import java.math.BigDecimal;
import java.time.Instant;

/**
 * The share of a payment taken on the Customers page that reached one opening due, as
 * {@link Payment} rows record it for bills. The money itself is the customer payment; this row
 * records which opening due it paid off, and how much of it.
 */
@Entity
@Table(name = "opening_due_payments")
@Getter @Setter
@NoArgsConstructor @AllArgsConstructor
@Builder
public class OpeningDuePayment {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "opening_due_id", nullable = false)
    private CustomerOpeningDue openingDue;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "customer_payment_id", nullable = false)
    private CustomerPayment customerPayment;

    @Column(nullable = false, precision = 12, scale = 2)
    private BigDecimal amount;

    @Column(name = "paid_at", updatable = false)
    @Builder.Default
    private Instant paidAt = Instant.now();

    @PrePersist
    protected void onCreate() {
        if (paidAt == null) paidAt = Instant.now();
    }
}
