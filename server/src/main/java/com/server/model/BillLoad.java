package com.server.model;

import jakarta.persistence.*;
import lombok.*;

import java.math.BigDecimal;
import java.time.Instant;

/**
 * Goods of one bill line loaded for delivery (Loading &amp; Delivery, 29 Oct 2026): how much,
 * from which godown, into which vehicle (if one was given), who loaded it and when, and once
 * delivered, who marked it and when. A line can be loaded in parts, from different godowns.
 * <p>
 * Stock left the bill's godown when the bill was saved. A part loaded from another godown moves
 * that much back into the bill's godown and out of this one ({@code DeliveryService}); cancelling,
 * returns and unloading put each part back where it went out from ({@code BillLoads}). Goods taken
 * back on the bill come off its loads ({@link #returnedQuantity}) once what was never loaded is used
 * up. Unloading (before delivery) deletes the row; delivered is final.
 */
@Entity
@Table(name = "bill_loads")
@Getter @Setter
@NoArgsConstructor @AllArgsConstructor
@Builder
public class BillLoad {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "shop_id", nullable = false)
    private Shop shop;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "bill_id", nullable = false)
    private Bill bill;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "bill_item_id", nullable = false)
    private BillItem billItem;

    /** The godown it went out from; null for a typed-in line (no product, so no stock). */
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "warehouse_id")
    private Warehouse warehouse;

    @Column(nullable = false, precision = 12, scale = 3)
    private BigDecimal quantity;

    /** Units of this load the customer gave back (a sale return), so they're no longer out. */
    @Column(name = "returned_quantity", nullable = false, precision = 12, scale = 3)
    @Builder.Default
    private BigDecimal returnedQuantity = BigDecimal.ZERO;

    /**
     * The vehicle's number as typed: trimmed, capitals, single spaces ("MP09 AB 1234"). Null when
     * none was given (the page stopped asking for it on 30 Oct 2026; older loads keep theirs).
     */
    @Column(length = 20)
    private String vehicle;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "loaded_by", nullable = false)
    private User loadedBy;

    @Column(name = "loaded_at", nullable = false)
    @Builder.Default
    private Instant loadedAt = Instant.now();

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "delivered_by")
    private User deliveredBy;

    /** When it was marked delivered; null while it's on the vehicle. */
    @Column(name = "delivered_at")
    private Instant deliveredAt;

    /** Id of the request that loaded it, so a retried load isn't loaded twice. */
    @Column(name = "client_request_id", length = 64)
    private String clientRequestId;

    /** Units of it still out with the customer or on the vehicle: loaded less given back. */
    public BigDecimal net() {
        return quantity.subtract(returnedQuantity != null ? returnedQuantity : BigDecimal.ZERO);
    }

    public boolean isDelivered() {
        return deliveredAt != null;
    }
}
