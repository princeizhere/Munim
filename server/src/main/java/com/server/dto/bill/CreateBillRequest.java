package com.server.dto.bill;

import com.server.util.ValidAmount;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.Data;
import java.math.BigDecimal;
import java.util.List;

@Data
public class CreateBillRequest {

    private Long customerId;

    @NotEmpty(message = "Bill must have at least one item")
    @Size(max = 500, message = "A bill can have at most 500 items")
    @Valid
    private List<BillItemRequest> items;

    @ValidAmount
    private BigDecimal discountAmount;
    private String discountType; // FLAT or PERCENT

    @ValidAmount
    private BigDecimal paidAmount;
    private String paymentMode; // CASH, UPI, CARD

    /** Billing's "Partial" (a split payment): this much of paidAmount came by UPI, the rest by cash. */
    @ValidAmount
    private BigDecimal upiAmount;

    @Size(max = 500, message = "Note can be at most 500 characters")
    private String notes;

    /** The firm's own Bills columns' values, by column key (FirmColumnsService); null: none. */
    private java.util.Map<String, String> extra;

    /** Warehouse the goods are dispatched from; null = the shop's default. */
    private Long warehouseId;

    /** Extra charges (labour, hamali, freight…), up to 5, added before the round-off; null or empty: none. */
    @Size(max = 5, message = "A bill can have at most 5 extra charges")
    private List<@Valid BillChargeLine> charges;

    /**
     * Client-generated id for this save. Retrying with the same id (after a timeout
     * or dropped reply) returns the bill already saved instead of creating another.
     */
    @Pattern(regexp = "[A-Za-z0-9-]{8,64}", message = "Invalid request id")
    private String clientRequestId;

    /** Billing's "Remind me" (yyyy-MM-dd): a phone notification that day at noon to collect what's due; none: no reminder. */
    private java.time.LocalDate remindOn;
}
