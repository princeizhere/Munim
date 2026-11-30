package com.server.dto.inventory;

import com.server.util.ValidQuantity;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.Data;

import java.util.List;
import java.math.BigDecimal;

/** Move stock from one warehouse to another. */
@Data
public class StockTransferRequest {

    @NotNull(message = "Choose the warehouse to move stock from")
    private Long fromWarehouseId;

    @NotNull(message = "Choose the warehouse to move stock to")
    private Long toWarehouseId;

    @NotEmpty(message = "Add at least one product")
    @Size(max = 500, message = "A transfer can have at most 500 products")
    @Valid
    private List<Line> items;

    @Size(max = 200, message = "Note must be at most 200 characters")
    private String note;

    /**
     * Client-generated id for this save, as for bills. Retrying with the same id (after a timeout
     * or dropped reply) moves nothing more: the transfer already made stands.
     */
    @Pattern(regexp = "[A-Za-z0-9-]{8,64}", message = "Invalid request id")
    private String clientRequestId;

    @Data
    public static class Line {
        @NotNull(message = "Product is required")
        private Long productId;

        @NotNull(message = "Quantity is required")
        @ValidQuantity
        private BigDecimal quantity;
    }
}
