package com.server.dto.inventory;

import lombok.AllArgsConstructor;
import lombok.Data;

import java.math.BigDecimal;
import java.util.List;

/** One product's stock as it is now: its total, and how much of it each warehouse holds. */
@Data
@AllArgsConstructor
public class ProductStock {
    private Long productId;
    private BigDecimal stockQuantity;
    private List<WarehouseStockRow> warehouses;
}
