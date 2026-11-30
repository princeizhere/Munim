package com.server.dto.customer;

import com.server.util.ValidAmount;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import lombok.Data;
import java.math.BigDecimal;
import java.time.LocalDate;

@Data
public class CustomerPaymentRequest {

    @NotNull(message = "Amount is required")
    @Positive(message = "Amount must be positive")
    @ValidAmount
    private BigDecimal amount;

    @NotNull(message = "Payment mode is required")
    private String paymentMode;

    @Size(max = 500, message = "Note can be at most 500 characters")
    private String notes;

    /**
     * Client-generated id for this save, as for bills. Retrying with the same id (after a
     * timeout or dropped reply) records nothing new: the payment already saved stands.
     */
    @Pattern(regexp = "[A-Za-z0-9-]{8,64}", message = "Invalid request id")
    private String clientRequestId;

    /**
     * LUMP_SUM (also when not given): clears the oldest bills and opening dues first. BILL_BY_BILL:
     * pays one bill or opening due, the one named by {@link #billId} or {@link #openingDueId}, or
     * with neither the one whose due is exactly the amount (the oldest of several).
     */
    @Pattern(regexp = "LUMP_SUM|BILL_BY_BILL", message = "Choose lump sum or bill by bill")
    private String allocation;

    /** Bill by bill: the bill this payment is for. */
    private Long billId;

    /** Bill by bill: the opening due this payment is for. */
    private Long openingDueId;

    /**
     * The day it was paid ({@code yyyy-MM-dd}): today or earlier, from 2000, and not before a bill or
     * opening due it pays. Left out: today.
     */
    private LocalDate paidOn;
}
