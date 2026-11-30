package com.server.model;

import jakarta.persistence.*;
import lombok.*;
import org.hibernate.annotations.SQLRestriction;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.HashSet;
import java.util.Set;

@Entity
@Table(name = "products")
@SQLRestriction("is_active = true")
@Getter @Setter
@NoArgsConstructor @AllArgsConstructor
@Builder
public class Product {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, length = 200)
    private String name;

    @Column(length = 50)
    private String barcode;

    @Column(length = 100)
    private String company;

    @Column(name = "selling_price", nullable = false, precision = 10, scale = 2)
    private BigDecimal sellingPrice;

    @Column(name = "wholesale_price", precision = 10, scale = 2)
    private BigDecimal wholesalePrice;

    /** The MRP printed on the pack: shown under the product on a bill; the bill itself is at the selling price. */
    @Column(name = "mrp", precision = 10, scale = 2)
    private BigDecimal mrp;

    /**
     * The big unit it's bought and sold in too ("CART", "CS", "BAG", "BOX"), and the pieces in one
     * (180): learned from a supplier's bill, or set on the product (owner, 15 Nov 2026), so "Xpert 1
     * carton" bills 180 pieces. Stock, the MRP and the prices stay a piece's. Both null when none.
     */
    @Column(name = "pack_unit", length = 20)
    private String packUnit;

    @Column(name = "pack_size", precision = 12, scale = 3)
    private BigDecimal packSize;

    /**
     * The price of one big unit when billed by the box (16 Nov 2026): a box of 24 can sell for less
     * than 24 pieces. Null: 24 × the selling price ({@link #boxPrice}). Cleared with the big unit.
     */
    @Column(name = "pack_price", precision = 10, scale = 2)
    private BigDecimal packPrice;

    @Column(name = "cost_price", precision = 10, scale = 2)
    private BigDecimal costPrice;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "category_id")
    private Category category;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "shop_id", nullable = false)
    private Shop shop;

    /**
     * Many-to-many: a single product can be sourced from multiple suppliers.
     * Backed by the product_suppliers junction table — Hibernate auto-creates
     * it via ddl-auto=update on first run after this change is deployed.
     */
    @ManyToMany(fetch = FetchType.LAZY)
    @JoinTable(
            name = "product_suppliers",
            joinColumns = @JoinColumn(name = "product_id"),
            inverseJoinColumns = @JoinColumn(name = "supplier_id"))
    @Builder.Default
    private Set<Supplier> suppliers = new HashSet<>();

    @Column(name = "stock_quantity", precision = 12, scale = 3)
    @Builder.Default
    private BigDecimal stockQuantity = BigDecimal.ZERO;

    @Column(name = "low_stock_threshold", precision = 12, scale = 3)
    @Builder.Default
    private BigDecimal lowStockThreshold = BigDecimal.TEN;

    @Column(length = 20)
    @Builder.Default
    private String unit = "piece";

    @Column(name = "is_incomplete")
    @Builder.Default
    private Boolean incomplete = false;

    @Column(name = "is_active")
    @Builder.Default
    private Boolean isActive = true;

    @Version
    private Long version;

    /** The firm's own columns' values (FirmColumnsService): a JSON object, column key to value. */
    @Column(columnDefinition = "text")
    private String extra;

    @Column(name = "created_at", updatable = false)
    @Builder.Default
    private Instant createdAt = Instant.now();

    @Column(name = "updated_at")
    @Builder.Default
    private Instant updatedAt = Instant.now();

    @PrePersist
    protected void onCreate() {
        if (createdAt == null) createdAt = Instant.now();
        if (updatedAt == null) updatedAt = Instant.now();
    }

    @PreUpdate
    protected void onUpdate() {
        updatedAt = Instant.now();
    }

    /** One big unit's price: its own box price, else the pieces × the selling price; null without a big unit or a price. */
    public BigDecimal boxPrice() {
        if (packSize == null || packSize.signum() <= 0) return null;
        if (packPrice != null && packPrice.signum() > 0) return packPrice;
        if (sellingPrice == null || sellingPrice.signum() <= 0) return null;
        return sellingPrice.multiply(packSize).setScale(2, java.math.RoundingMode.HALF_UP);
    }
}
