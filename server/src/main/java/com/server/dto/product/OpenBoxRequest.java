package com.server.dto.product;

import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import lombok.Data;

import java.math.BigDecimal;

/**
 * Opens a product sold by the box into pieces (owner, 19 Nov 2026): "Also sold as piece". The product
 * is kept the other way round from then on: its unit is the piece, and the box is its big unit.
 */
@Data
public class OpenBoxRequest {
    /** The piece's unit; blank as PC. */
    @Size(max = 20, message = "The piece unit can be at most 20 characters")
    private String pieceUnit;

    @NotNull(message = "Type how many pieces are in one box")
    @Min(value = 2, message = "A box holds at least 2 pieces")
    @Max(value = 100000, message = "A box can hold at most 1,00,000 pieces")
    private Integer piecesPerBox;

    /** One piece's selling price; empty: the box's price ÷ the pieces. */
    @Positive(message = "The piece price must be above 0")
    @Digits(integer = 8, fraction = 2, message = "The piece price can have at most 8 digits and 2 decimals")
    private BigDecimal piecePrice;
}
