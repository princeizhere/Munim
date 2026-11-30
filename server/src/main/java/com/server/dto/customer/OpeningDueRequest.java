package com.server.dto.customer;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * A corrected opening due (Owner and Manager): its date (may be empty) and amount. Its number is
 * Munim's and the number written on the paper is a note, so neither can be changed: a
 * "reference" an older client still sends is ignored (28 Oct 2026).
 */
@Data
@JsonIgnoreProperties({"reference", "writtenRef"})
public class OpeningDueRequest {

    /** Null: the paper bill has no date (it then counts as the oldest). */
    private LocalDate billDate;

    @NotNull(message = "Enter the amount")
    @Positive(message = "The amount must be more than 0")
    private BigDecimal amount;
}
