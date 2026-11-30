package com.server.dto.product;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;

import java.math.BigDecimal;

/**
 * Summary counters for the Products page header cards. Computed with SQL
 * aggregates so the client no longer has to download the entire catalogue
 * (two ~166 kB responses) just to render three numbers.
 */
@Data
@AllArgsConstructor
@Builder
public class ProductStatsResponse {
    private BigDecimal totalInventoryValue;
    private long lowStockCount;
    private long totalProducts;
}
