package com.server.dto.bill;

import com.server.util.ValidQuantity;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.Data;

import java.util.List;
import java.math.BigDecimal;

/** Return goods from a bill. */
@Data
public class CreateSaleReturnRequest {

    @NotEmpty(message = "Select at least one item to return")
    @Size(max = 500, message = "A return can have at most 500 items")
    @Valid
    private List<Line> items;

    /** CASH / UPI / CARD — required only if part of the value is refunded. */
    private String refundMode;

    /** Put the goods back in stock (default true). False = damaged/expired, written off. */
    private Boolean restock;

    @Size(max = 300, message = "Reason must be at most 300 characters")
    private String reason;

    /**
     * Client-generated id for this save, as for bills. Retrying with the same id (after a timeout
     * or dropped reply) records nothing new: the return already saved stands.
     */
    @Pattern(regexp = "[A-Za-z0-9-]{8,64}", message = "Invalid request id")
    private String clientRequestId;

    @Data
    public static class Line {
        @NotNull(message = "Bill item is required")
        private Long billItemId;

        @NotNull(message = "Quantity is required")
        @ValidQuantity
        private BigDecimal quantity;
    }
}
