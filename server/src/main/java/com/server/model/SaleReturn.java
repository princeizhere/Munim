package com.server.model;

import jakarta.persistence.*;
import lombok.*;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/**
 * Goods a customer returns against a bill. The return value first reduces what
 * is still due on the bill (and the customer's balance); anything beyond that is
 * refunded. Returned units go back into stock unless written off (restocked=false).
 */
@Entity
@Table(name = "sale_returns")
@Getter @Setter
@NoArgsConstructor @AllArgsConstructor
@Builder
public class SaleReturn {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "bill_id", nullable = false)
    private Bill bill;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "shop_id", nullable = false)
    private Shop shop;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "customer_id")
    private Customer customer;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "created_by", nullable = false)
    private User createdBy;

    /** Bill number + "-R" + sequence, e.g. "21-10-26-0001-R1". */
    @Column(name = "return_number", nullable = false, length = 40)
    private String returnNumber;

    /** Value of the returned goods (at the bill's effective rates). */
    @Column(name = "total_amount", nullable = false, precision = 12, scale = 2)
    private BigDecimal totalAmount;

    /** Part of the value settled by reducing the bill's due. */
    @Column(name = "due_adjusted", nullable = false, precision = 12, scale = 2)
    private BigDecimal dueAdjusted;

    /** Part of the value paid back to the customer. */
    @Column(name = "refund_amount", nullable = false, precision = 12, scale = 2)
    private BigDecimal refundAmount;

    @Enumerated(EnumType.STRING)
    @Column(name = "refund_mode", length = 20)
    private Payment.PaymentMode refundMode;

    /** False when the goods were damaged/expired and written off instead of restocked. */
    @Column(nullable = false)
    @Builder.Default
    private Boolean restocked = true;

    @Column(length = 300)
    private String reason;

    /** Client id of the request that recorded this return, so a retried save records it once (one per bill). */
    @Column(name = "client_request_id", length = 64)
    private String clientRequestId;

    @OneToMany(mappedBy = "saleReturn", cascade = CascadeType.ALL, orphanRemoval = true)
    @Builder.Default
    private List<SaleReturnItem> items = new ArrayList<>();

    @Column(name = "created_at", updatable = false)
    @Builder.Default
    private Instant createdAt = Instant.now();

    @PrePersist
    protected void onCreate() {
        if (createdAt == null) createdAt = Instant.now();
    }
}
