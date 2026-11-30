package com.server.dto.bill;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import java.math.BigDecimal;
import java.util.List;

@Data
@AllArgsConstructor
@Builder
public class BillResponse {
    private Long id;
    private String billNumber;
    private Long customerId;
    private String customerName;
    private String customerPhone;
    /** The customer's area or city (Customer.city), for the "Bill to" block; null for none or a walk-in. */
    private String customerArea;
    private Long shopId;
    /** Shop details for the printed bill header. */
    private String shopName;
    private String shopAddress;
    private String shopPhone;
    /** Warehouse the goods were dispatched from (null on pre-warehouse bills). */
    private Long warehouseId;
    private String warehouseName;
    private String shopLogoUrl;
    /** The firm's terms for the foot of the bill, or null: none set (Settings). */
    private String billTerms;
    private String createdByName;
    private BigDecimal subtotal;
    private BigDecimal discountAmount;
    private String discountType;
    private BigDecimal taxAmount;
    /** What rounding to the nearest rupee added (negative: took off), already in totalAmount; 0 when none. */
    private BigDecimal roundOff;
    /** The bill's extra charges (labour, freight…) in order, already in totalAmount; empty: none. A null note prints as "Extra charge". */
    private List<BillChargeLine> charges;
    private BigDecimal totalAmount;
    /** Billing's "Remind me" day (yyyy-MM-dd); null: no reminder. */
    private String remindOn;
    private BigDecimal paidAmount;
    private BigDecimal dueAmount;
    private String status;
    private String notes;
    /** The firm's own columns' values, by column key; null when none. */
    private java.util.Map<String, String> extra;
    private List<BillItemResponse> items;
    private List<PaymentResponse> payments;
    /** Value of goods returned (net sale = totalAmount − returnedAmount). */
    private BigDecimal returnedAmount;
    /** Money paid back to the customer for returns. */
    private BigDecimal refundedAmount;
    private List<SaleReturnResponse> returns;
    private String createdAt;
    /** Null unless the bill's items/customer have been edited. */
    private String editedAt;
    /** Who edited it last (null if never edited), from the activity log. */
    private String editedByName;
    /** Who cancelled it, and when (null unless cancelled). */
    private String cancelledByName;
    private String cancelledAt;
    /** Bill detail only: everything done to the bill, oldest first (made, payments, edits, returns, cancel, shares). */
    private List<com.server.dto.activity.ActivityResponse> history;
}
