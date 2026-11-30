package com.server.dto.bill;

import java.math.BigDecimal;
import java.util.List;

/**
 * A deleted bill as it was the moment it was deleted, shown read-only under Deleted Bills. Since
 * 29 Oct 2026 it's kept whole, as JSON, in the bill's {@code BILL_DELETED} activity entry
 * ({@code audit_log.snapshot}): each line with its unit and line total, every amount, each payment
 * and return with who took it, and who made, last edited and cancelled the bill. An entry from
 * before has no copy; what it kept is read back into this shape and the rest is null
 * ({@code DeletedBillService}). Times are ISO instants.
 */
public record DeletedBillCopy(
        String billNumber,
        /** ACTIVE or CANCELLED when it was deleted. */
        String status,
        String customerName,
        String customerPhone,
        /** The godown its goods left from. */
        String warehouseName,
        String createdByName,
        String createdAt,
        String editedByName,
        String editedAt,
        String cancelledByName,
        String cancelledAt,
        BigDecimal subtotal,
        BigDecimal discountAmount,
        String discountType,
        BigDecimal taxAmount,
        /** Rounding to the nearest rupee (5 Nov 2026); null on copies from before. */
        BigDecimal roundOff,
        /** The extra charges (9 Nov 2026), each with its note; null on copies from before. */
        List<BillChargeLine> charges,
        BigDecimal totalAmount,
        BigDecimal paidAmount,
        BigDecimal dueAmount,
        BigDecimal returnedAmount,
        BigDecimal refundedAmount,
        String notes,
        List<Item> items,
        List<Payment> payments,
        List<Return> returns) {

    /** One line: {@code unit} is the product's ("kg"); null for an item typed in, or an older entry. */
    public record Item(String productName, BigDecimal quantity, String unit, BigDecimal unitPrice,
                       BigDecimal totalPrice, BigDecimal returnedQuantity) {}

    public record Payment(BigDecimal amount, String paymentMode, String paidAt, String receivedByName, String notes) {}

    /** Goods taken back on the bill. */
    public record Return(String returnNumber, String createdAt, String createdByName, BigDecimal totalAmount,
                         BigDecimal dueAdjusted, BigDecimal refundAmount, String refundMode, Boolean restocked,
                         String reason, List<ReturnItem> items) {}

    public record ReturnItem(String productName, BigDecimal quantity, BigDecimal unitPrice, BigDecimal totalPrice) {}
}
