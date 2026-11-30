package com.server.model;

import jakarta.persistence.*;
import lombok.*;
import org.hibernate.annotations.DynamicUpdate;

import java.time.Instant;

/**
 * A godown / storage location of a shop. Every shop has exactly one default
 * warehouse (a new firm's is its Shop; older firms' "Main Godown" until renamed);
 * stock movements that don't name a warehouse use it.
 * <p>
 * Saves write only the columns that changed: a rename writes the name and address, a
 * default change only {@code is_default}. A rename saved while another tab makes the
 * same warehouse the default (or the other way round) then can't put back the old value
 * of what the other one changed.
 */
@Entity
@Table(name = "warehouses")
@DynamicUpdate
@Getter @Setter
@NoArgsConstructor @AllArgsConstructor
@Builder
public class Warehouse {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "shop_id", nullable = false)
    private Shop shop;

    @Column(nullable = false, length = 100)
    private String name;

    @Column(length = 300)
    private String address;

    @Column(name = "is_default", nullable = false)
    @Builder.Default
    private Boolean isDefault = false;

    @Column(nullable = false)
    @Builder.Default
    private Boolean active = true;

    /**
     * The firm's shop counter ("Shop", 30 Oct 2026): the loose stock kept at the shop. Bill lines
     * ticked "packed at shop" take their stock from it and count as loaded at billing. One per firm
     * (data.sql, {@code StockService.shopWarehouse}); never the default, never switched off or renamed,
     * and never picked for the other lines of a bill. It holds stock like any godown, so Inventory
     * shows it and stock is moved into it with a transfer. Null on rows from before: not the Shop.
     */
    @Column(name = "is_shop")
    @Builder.Default
    private Boolean isShop = false;

    @Column(name = "created_at", updatable = false)
    @Builder.Default
    private Instant createdAt = Instant.now();
}
