package com.server.dto.product;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import java.math.BigDecimal;

@Data
@AllArgsConstructor
@Builder
public class PriceHistoryResponse {
    private Long id;
    private BigDecimal oldPrice;
    private BigDecimal newPrice;
    private String changedBy;
    private String changedAt;
}
