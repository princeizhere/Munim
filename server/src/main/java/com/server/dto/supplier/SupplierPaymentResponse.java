package com.server.dto.supplier;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import java.math.BigDecimal;

@Data
@AllArgsConstructor
@Builder
public class SupplierPaymentResponse {
    private Long id;
    private BigDecimal amount;
    private String paymentMode;
    private String paidByName;
    private String notes;
    private String paidAt;
}
