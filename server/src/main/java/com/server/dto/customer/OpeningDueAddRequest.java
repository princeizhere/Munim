package com.server.dto.customer;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * One due added by hand to one customer (Add Due on the Customers page, owner 25 Nov 2026): what they
 * owed from before Munim, saved as an opening due as Import Dues saves a typed line.
 */
@Data
public class OpeningDueAddRequest {

    /** The bill or khata number written on the paper, when there is one. */
    @Size(max = 60, message = "The bill number is too long")
    private String writtenRef;

    /** Null: no date (it then counts as the oldest). */
    private LocalDate billDate;

    @NotNull(message = "Enter the amount")
    @Positive(message = "The amount must be more than 0")
    private BigDecimal amount;
}
