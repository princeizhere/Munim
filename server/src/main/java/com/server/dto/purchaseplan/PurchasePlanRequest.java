package com.server.dto.purchaseplan;

import com.server.util.ValidQuantity;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.Data;
import java.math.BigDecimal;

@Data
public class PurchasePlanRequest {
    @NotNull(message = "Product ID is required")
    private Long productId;

    @NotNull(message = "Quantity is required")
    @ValidQuantity
    private BigDecimal quantity;

    /** Optional supplier preference. */
    private Long supplierId;

    @Size(max = 500, message = "Note can be at most 500 characters")
    private String notes;
}
