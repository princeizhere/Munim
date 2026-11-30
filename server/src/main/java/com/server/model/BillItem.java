package com.server.model;

import jakarta.persistence.*;
import lombok.*;
import java.math.BigDecimal;

@Entity
@Table(name = "bill_items")
@Getter @Setter
@NoArgsConstructor @AllArgsConstructor
@Builder
public class BillItem {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "bill_id", nullable = false)
    private Bill bill;

    // Nullable: custom / free-text line items (e.g. a spoken product not in the
    // catalog) have no linked Product. productName still holds the display name.
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "product_id")
    private Product product;

    @Column(name = "product_name", nullable = false, length = 200)
    private String productName;

    @Column(nullable = false, precision = 12, scale = 3)
    private BigDecimal quantity;

    /**
     * The unit the line was billed in: the product's unit when the line was made (kept when the
     * product's unit changes later), or one typed in for a custom line. Null when none was given.
     */
    @Column(length = 20)
    private String unit;

    @Column(name = "unit_price", nullable = false, precision = 10, scale = 2)
    private BigDecimal unitPrice;

    @Column(name = "total_price", nullable = false, precision = 10, scale = 2)
    private BigDecimal totalPrice;

    /**
     * Cost of one unit when the bill was made: the latest purchase price, else the
     * product's cost price. Kept so profit reports don't change when costs change
     * later. Null for custom lines, items with no known cost, and bills made before
     * this was recorded (reports then fall back to the purchase price as of the bill date).
     */
    @Column(name = "cost_price", precision = 12, scale = 2)
    private BigDecimal costPrice;

    /**
     * Where the line's stock went out from when it was billed (30 Oct 2026): the firm's Shop for a
     * line ticked "packed at shop", else the godown picked for it. Edits, cancelling, deleting and
     * returns put the stock back here (and loading from another godown moves it here first;
     * BillLoads). Null for a custom line (no stock); lines saved before took their bill's godown
     * (data.sql), and code falls back line → bill → the firm's default. Never printed or shared.
     */
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "warehouse_id")
    private Warehouse warehouse;

    /**
     * Pieces in one of this line's units when it was billed by the box (16 Nov 2026): "2 BOX" of a
     * product whose box holds 24 is quantity 2, pack size 24, and 48 pieces leave stock. The line's
     * quantity, price, returns and loads are all in boxes; only stock is counted in pieces
     * ({@link #pieces}). Kept as it was billed, so changing the product's box later never changes
     * this bill. Null for a line billed by the piece (and every custom line).
     */
    @Column(name = "pack_size", precision = 12, scale = 3)
    private BigDecimal packSize;

    /** Units of this line already returned by the customer (sale returns). */
    @Column(name = "returned_quantity", precision = 12, scale = 3)
    @Builder.Default
    private BigDecimal returnedQuantity = BigDecimal.ZERO;

    /** Units still returnable. */
    public BigDecimal remainingQuantity() {
        return quantity.subtract(returnedQuantity != null ? returnedQuantity : BigDecimal.ZERO);
    }

    /** Billed by the box ({@link #packSize}). */
    public boolean inPacks() {
        return packSize != null && packSize.signum() > 0;
    }

    /** {@code q} of this line's units in stock's units (pieces): q × the box size for a box line. */
    public BigDecimal pieces(BigDecimal q) {
        return inPacks() ? q.multiply(packSize) : q;
    }

    /** {@code pieces} of stock in this line's units: ÷ the box size for a box line (to 3 decimals, down). */
    public BigDecimal ofPieces(BigDecimal pieces) {
        return inPacks() ? pieces.divide(packSize, 3, java.math.RoundingMode.DOWN) : pieces;
    }
}
