package com.server.dto.bill;

import com.server.util.ValidAmount;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.Data;

import java.math.BigDecimal;
import java.util.List;

/**
 * Edit a saved bill: replaces its customer and items. Payments already
 * recorded stay as they are; an optional extra payment can be collected now,
 * and the due amount is recalculated from the new total.
 */
@Data
public class UpdateBillRequest {

    private Long customerId;

    @NotEmpty(message = "Bill must have at least one item")
    @Size(max = 500, message = "A bill can have at most 500 items")
    @Valid
    private List<BillItemRequest> items;

    /** Extra amount collected now towards the new balance (optional, 0 = none). */
    @ValidAmount
    private BigDecimal paidAmount;

    /** CASH / UPI / CARD — required when paidAmount &gt; 0. */
    private String paymentMode;

    /** Billing's "Partial" (a split payment): this much of paidAmount came by UPI, the rest by cash. */
    @ValidAmount
    private BigDecimal upiAmount;

    /**
     * Extra charges (labour, hamali, freight…), up to 5, added before the round-off. The list replaces the
     * bill's: empty takes them all off. Null (an app from before 9 Nov 2026) keeps the bill's charges.
     */
    @Size(max = 5, message = "A bill can have at most 5 extra charges")
    private List<@Valid BillChargeLine> charges;

    /**
     * Client-generated id for this save, as for bills. Retrying with the same id (after a timeout
     * or dropped reply) changes nothing more: the amount collected with the edit is taken once.
     */
    @Pattern(regexp = "[A-Za-z0-9-]{8,64}", message = "Invalid request id")
    private String clientRequestId;

    /** Billing's "Remind me" (yyyy-MM-dd); none: no reminder (an edit always sets it, so none takes it off). */
    private java.time.LocalDate remindOn;
}
