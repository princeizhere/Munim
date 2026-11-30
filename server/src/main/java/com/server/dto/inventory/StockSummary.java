package com.server.dto.inventory;

import java.math.BigDecimal;

/**
 * The stock page's cards over every product not deleted: how many there are, how many are at or
 * under their low-stock level (out of stock included), and the stock's value at cost.
 */
public record StockSummary(long totalProducts, long lowStockCount, BigDecimal valuation) {}
