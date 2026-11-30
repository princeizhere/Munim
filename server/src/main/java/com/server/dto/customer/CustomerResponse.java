package com.server.dto.customer;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import java.math.BigDecimal;

@Data
@AllArgsConstructor
@Builder
public class CustomerResponse {
    private Long id;
    private String name;
    private String phone;
    private String city;
    private Long shopId;
    private BigDecimal totalDue;
    private String notes;
    /** The firm's own columns' values, by column key; null when none. */
    private java.util.Map<String, String> extra;
    private String lastPaymentDate;
    private BigDecimal lastPaymentAmount;
}
