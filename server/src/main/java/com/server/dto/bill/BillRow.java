package com.server.dto.bill;

import com.server.model.Bill;
import lombok.Getter;

import java.math.BigDecimal;
import java.time.Instant;

/**
 * One row of the Bill Ledger (GET /bills?view=rows): what its table, Export and row actions use,
 * read in one query with no lines, payments or returns. A bill opens whole in its panel
 * (GET /bills/{id}). The values read as {@link BillResponse} gives them.
 */
@Getter
public class BillRow {
    private final Long id;
    private final String billNumber;
    private final Long customerId;
    private final String customerName;
    private final String createdAt;
    private final String createdByName;
    private final BigDecimal totalAmount;
    private final BigDecimal paidAmount;
    private final BigDecimal dueAmount;
    private final BigDecimal returnedAmount;
    private final String status;
    /** The firm's own columns' values, by column key; null when none. */
    private final java.util.Map<String, String> extra;

    public BillRow(Long id, String billNumber, Long customerId, String customerName, Instant createdAt, String createdByName,
                   BigDecimal totalAmount, BigDecimal paidAmount, BigDecimal dueAmount, BigDecimal returnedAmount,
                   Bill.BillStatus status, String extra) {
        this.id = id;
        this.billNumber = billNumber;
        this.customerId = customerId;
        this.customerName = customerId != null ? customerName : "Walk-in Customer";
        this.createdAt = createdAt.toString();
        this.createdByName = createdByName;
        this.totalAmount = totalAmount;
        this.paidAmount = paidAmount;
        this.dueAmount = dueAmount;
        this.returnedAmount = returnedAmount != null ? returnedAmount : BigDecimal.ZERO;
        this.status = status.name();
        this.extra = com.server.util.ExtraValues.parse(extra);
    }
}
