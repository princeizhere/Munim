package com.server.dto.purchase;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import java.math.BigDecimal;

@Data
@AllArgsConstructor
@Builder
public class PurchaseItemResponse {
    private Long id;
    private Long productId;
    private String productName;
    private BigDecimal quantity;
    /** The unit the goods were bought in; null when it has none. */
    private String unit;
    private BigDecimal costPrice;
    private BigDecimal totalPrice;
}
