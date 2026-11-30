package com.server.dto.bill;

import com.server.util.ValidAmount;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import lombok.Data;
import java.math.BigDecimal;
import java.time.LocalDate;

@Data
public class PaymentRequest {

    @NotNull(message = "Amount is required")
    @Positive(message = "Amount must be positive")
    @ValidAmount
    private BigDecimal amount;

    @NotNull(message = "Payment mode is required")
    private String paymentMode; // CASH, UPI, CARD

    @Size(max = 500, message = "Note can be at most 500 characters")
    private String notes;

    /**
     * Client-generated id for this save, as for bills. Retrying with the same id (after a
     * timeout or dropped reply) records nothing new: the payment already saved stands.
     */
    @Pattern(regexp = "[A-Za-z0-9-]{8,64}", message = "Invalid request id")
    private String clientRequestId;

    /** The day it was paid ({@code yyyy-MM-dd}): today or earlier, not before the bill's day. Left out: today. */
    private LocalDate paidOn;
}
