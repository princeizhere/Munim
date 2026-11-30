package com.server.dto.supplier;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import java.math.BigDecimal;

@Data
@AllArgsConstructor
@Builder
public class SupplierResponse {
    private Long id;
    private String name;
    private String phone;
    private String gstin;
    private String company;
    /**
     * The companies bought from them (owner, 22 Nov 2026): the companies of the products of their
     * purchases (cancelled ones left out) and of the products linked to them, the most bought first
     * (by purchase value), then the typed {@link #company} when it isn't one of them. Names only.
     */
    private java.util.List<String> companies;
    /** The firm's own columns' values, by column key; null when none. */
    private java.util.Map<String, String> extra;
    private Long shopId;
    private BigDecimal totalDue;
    private String lastPaymentDate;
    private BigDecimal lastPaymentAmount;
}
