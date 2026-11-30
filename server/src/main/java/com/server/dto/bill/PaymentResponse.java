package com.server.dto.bill;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import java.math.BigDecimal;

@Data
@AllArgsConstructor
@Builder
public class PaymentResponse {
    private Long id;
    private BigDecimal amount;
    private String paymentMode;
    private String receivedByName;
    private String notes;
    private String paidAt;
}
