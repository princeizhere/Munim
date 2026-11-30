package com.server.dto.inventory;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import java.math.BigDecimal;

@Data
@AllArgsConstructor
@Builder
public class StockHistoryResponse {
    private Long id;
    private Long productId;
    private String productName;
    private String changeType;
    private BigDecimal quantityChange;
    private BigDecimal stockBefore;
    private BigDecimal stockAfter;
    private String reason;
    /** Warehouse of the movement (null on pre-warehouse history). */
    private String warehouseName;
    private Long referenceId;
    private String changedBy;
    private String changedAt;
}
