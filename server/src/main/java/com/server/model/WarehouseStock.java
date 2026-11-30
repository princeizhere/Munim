package com.server.model;

import jakarta.persistence.*;
import lombok.*;

import java.math.BigDecimal;

/**
 * Quantity of one product held in one warehouse. A product's
 * {@code stockQuantity} is always the sum of its rows here.
 */
@Entity
@Table(name = "warehouse_stock",
        uniqueConstraints = @UniqueConstraint(name = "uk_warehouse_stock", columnNames = {"warehouse_id", "product_id"}))
@Getter @Setter
@NoArgsConstructor @AllArgsConstructor
@Builder
public class WarehouseStock {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "warehouse_id", nullable = false)
    private Warehouse warehouse;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "product_id", nullable = false)
    private Product product;

    @Column(nullable = false, precision = 12, scale = 3)
    @Builder.Default
    private BigDecimal quantity = BigDecimal.ZERO;
}
