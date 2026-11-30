package com.server.dto.inventory;

import com.server.util.ValidQuantity;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.Data;
import java.math.BigDecimal;

@Data
public class StockAdjustRequest {

    @NotNull(message = "Product ID is required")
    private Long productId;

    @NotNull(message = "Quantity change is required")
    @ValidQuantity(signed = true)
    private BigDecimal quantityChange; // positive = add, negative = reduce

    /** Why, in the stock history (stock_history.reason: at most 200). */
    @Size(max = 200, message = "Reason can be at most 200 characters")
    private String reason;

    /** Warehouse being adjusted; null = the shop's default. */
    private Long warehouseId;

    /**
     * The stock the person saw when they worked out the change: the warehouse's count when
     * {@code warehouseId} is given, else the product's total. If the stock has moved since
     * (a sale in between), the adjustment is refused (409) instead of applied to a count
     * nobody saw. Optional: without it the change is applied as before.
     */
    private BigDecimal expectedQuantity;
}
