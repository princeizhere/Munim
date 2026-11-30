package com.server.dto.purchase;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import java.math.BigDecimal;
import java.util.List;

@Data
@AllArgsConstructor
@Builder
public class PurchaseResponse {
    private Long id;
    private String purchaseNumber;
    private String supplierReference;
    private String status;
    private Long supplierId;
    private String supplierName;
    /** Warehouse the goods were received into (null on pre-warehouse purchases). */
    private String warehouseName;
    private BigDecimal totalAmount;
    /** The bill's carting, tax and round-off (in totalAmount); null when none. */
    private BigDecimal otherCharges;
    private BigDecimal paidAmount;
    private BigDecimal dueAmount;
    /** CASH, UPI, BANK, or null when not recorded. */
    private String paymentMode;
    private String notes;
    private List<PurchaseItemResponse> items;
    private String purchasedAt;
    /** Who recorded it. */
    private String createdByName;
    /** Who cancelled it, and when (null unless cancelled), from the activity log. */
    private String cancelledByName;
    private String cancelledAt;
}
