package com.server.dto.customer;

import com.fasterxml.jackson.annotation.JsonInclude;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import java.math.BigDecimal;
import java.util.List;

@Data
@AllArgsConstructor
@Builder
public class CustomerPaymentResponse {
    private Long id;
    private BigDecimal amount;
    private String paymentMode;
    private String receivedByName;
    private String notes;
    private String paidAt;
    /** LUMP_SUM or BILL_BY_BILL: how the payment was entered. */
    private String allocation;
    /** The bills and opening dues it paid, oldest first. */
    private List<PaidTo> paidTo;
    /**
     * The customer's total due once this payment is taken: only on the answer to recording one,
     * so the Customers page updates the row without reading the whole list again.
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    private BigDecimal customerDue;

    /**
     * One bill ({@code BILL}) or opening due ({@code OPENING_DUE}) a payment reached: its number or
     * reference, its date, how much of the payment went to it, and (when the payment is taken)
     * whether that cleared it. {@code BALANCE}: what it paid of an older balance no bill carries;
     * {@code ADVANCE}: what it still keeps as the customer's advance (money of a bill moved, deleted or cancelled).
     */
    public record PaidTo(String kind, Long id, String reference, String date, BigDecimal amount, Boolean cleared) {}
}
