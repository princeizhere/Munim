package com.server.dto.purchaseplan;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import java.math.BigDecimal;

@Data
@AllArgsConstructor
@Builder
public class PurchasePlanResponse {
    private Long id;
    private Long productId;
    private String productName;
    private Long supplierId;
    private String supplierName;
    private BigDecimal quantity;
    /** The product's unit (a plan is bought in the product's unit of the day). */
    private String unit;
    private String notes;
    private String status;
    private Long fulfilledPurchaseId;
    private String createdAt;
    private String fulfilledAt;
}
