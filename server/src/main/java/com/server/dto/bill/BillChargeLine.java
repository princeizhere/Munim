package com.server.dto.bill;

import com.server.util.ValidAmount;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;

/**
 * One extra charge on a bill (labour, hamali, freight…): what a save sends, and what a bill shows.
 * {@code note} is null when none was typed (it prints as "Extra charge"); on the bill link it's the
 * label already.
 */
public record BillChargeLine(
        @Size(max = 60, message = "An extra charge's note can be at most 60 characters")
        String note,
        @NotNull(message = "Each extra charge needs an amount")
        @ValidAmount
        @DecimalMin(value = "0.01", message = "An extra charge must be above 0")
        @Digits(integer = 8, fraction = 2, message = "An extra charge can be at most 8 digits with 2 decimals")
        BigDecimal amount) {
}
