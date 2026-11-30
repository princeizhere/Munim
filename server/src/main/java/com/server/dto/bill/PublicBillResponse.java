package com.server.dto.bill;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;

import java.math.BigDecimal;
import java.util.List;

/**
 * A bill as its customer sees it through a shared link: the firm, the items and the totals.
 * Nothing else about the firm or the customer (no phone numbers, no other bills).
 */
@Data
@AllArgsConstructor
@Builder
public class PublicBillResponse {
    private String firmName;
    private String firmAddress;
    private String firmPhone;
    private String firmLogoUrl;
    private String billNumber;
    private String createdAt;
    /** ACTIVE or CANCELLED. */
    private String status;
    private String customerName;
    private List<Item> items;
    private BigDecimal subtotal;
    /** Money taken off by the discount (0 when none). */
    private BigDecimal discount;
    /** What rounding to the nearest rupee added (negative: took off); 0 when none. */
    private BigDecimal roundOff;
    /** The bill's extra charges (labour, freight…), already in total; each note is its label ("Extra charge" when none). */
    private List<BillChargeLine> charges;
    private BigDecimal total;
    private BigDecimal returned;
    private BigDecimal paid;
    private BigDecimal due;
    private String pdfFileName;

    @Data
    @AllArgsConstructor
    @Builder
    public static class Item {
        private String name;
        private BigDecimal quantity;
        /** The unit the line was billed in; null when it has none. */
        private String unit;
        private BigDecimal unitPrice;
        private BigDecimal totalPrice;
        private BigDecimal returnedQuantity;
    }
}
