package com.server.dto.bill;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;

import java.math.BigDecimal;
import java.util.List;

@Data
@AllArgsConstructor
@Builder
public class SaleReturnResponse {
    private Long id;
    private String returnNumber;
    private BigDecimal totalAmount;
    private BigDecimal dueAdjusted;
    private BigDecimal refundAmount;
    private String refundMode;
    private Boolean restocked;
    private String reason;
    private String createdByName;
    private String createdAt;
    private List<Item> items;

    @Data
    @AllArgsConstructor
    @Builder
    public static class Item {
        private String productName;
        private BigDecimal quantity;
        /** The bill line's unit; null when it has none. */
        private String unit;
        private BigDecimal unitPrice;
        private BigDecimal totalPrice;
    }
}
