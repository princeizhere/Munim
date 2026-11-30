package com.server.model;

import jakarta.persistence.*;
import lombok.*;
import java.math.BigDecimal;

@Entity
@Table(name = "purchase_items")
@Getter @Setter
@NoArgsConstructor @AllArgsConstructor
@Builder
public class PurchaseItem {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "purchase_id", nullable = false)
    private Purchase purchase;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "product_id", nullable = false)
    private Product product;

    @Column(nullable = false, precision = 12, scale = 3)
    private BigDecimal quantity;

    /** The product's unit when the goods were bought (kept when the product's unit changes later). */
    @Column(length = 20)
    private String unit;

    /**
     * Pieces in one of this line's units when the goods were bought by the box: a product bought by
     * the BOX and later "Also sold as piece" (1 BOX = 12 PC) keeps its "10 BOX at 50" lines, which are
     * 120 pieces at 4.17 (owner, 22 Nov 2026). Null: the quantity and cost are in the product's own unit.
     */
    @Column(name = "pack_size", precision = 12, scale = 3)
    private BigDecimal packSize;

    /** {@code q} of this line's units in stock's units (pieces): q × the box size for a box line. */
    public BigDecimal pieces(BigDecimal q) {
        return packSize != null && packSize.signum() > 0 ? q.multiply(packSize) : q;
    }

    /** The godown this line's goods went into; null on older purchases (the purchase's godown). */
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "warehouse_id", foreignKey = @ForeignKey(name = "fk_purchase_items_warehouse"))
    private Warehouse warehouse;

    @Column(name = "cost_price", nullable = false, precision = 10, scale = 2)
    private BigDecimal costPrice;

    @Column(name = "total_price", nullable = false, precision = 10, scale = 2)
    private BigDecimal totalPrice;
}
