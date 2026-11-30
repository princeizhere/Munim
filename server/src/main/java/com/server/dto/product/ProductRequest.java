package com.server.dto.product;

import com.server.service.ProductService;
import com.server.util.ValidQuantity;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import lombok.Data;
import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;

/**
 * A new product (POST), or the new values for one (PUT).
 * <p>
 * On update, the {@code Optional} fields tell "left out" from "cleared", so a form
 * that doesn't show a field never erases it:
 * <ul>
 *   <li>left out of the JSON: the field is null here, and the product keeps its value;</li>
 *   <li>sent as {@code null}: {@code Optional.empty()}, and the value is cleared;</li>
 *   <li>sent with a value: the value is set.</li>
 * </ul>
 * These are barcode, company, wholesalePrice, costPrice, mrp and categoryId. unit,
 * lowStockThreshold and supplierIds keep their value when left out or sent as null
 * (an empty supplierIds list clears the suppliers). name and sellingPrice are required.
 * On create, left out and null both mean "none".
 * <p>
 * stockQuantity is the opening stock on create. On update it may only be left out or
 * sent unchanged: a different value is refused, as stock changes go through Adjust stock.
 */
@Data
public class ProductRequest {

    @NotBlank(message = "Product name is required")
    @Size(max = 200)
    private String name;

    private Optional<@Size(max = 50) String> barcode;

    private Optional<@Size(max = 100) String> company;

    @NotNull(message = "Selling price is required")
    @Positive(message = "Selling price must be positive")
    @Digits(integer = 8, fraction = 2, message = "Selling price can have at most 8 digits and 2 decimals")
    private BigDecimal sellingPrice;

    // At most Rs 9,99,99,999.99, as the price columns hold (numeric(10,2)).
    private Optional<@Digits(integer = 8, fraction = 2, message = "Wholesale price can have at most 8 digits and 2 decimals")
            BigDecimal> wholesalePrice;
    private Optional<@Digits(integer = 8, fraction = 2, message = "Cost price can have at most 8 digits and 2 decimals")
            BigDecimal> costPrice;
    private Optional<@Digits(integer = 8, fraction = 2, message = "MRP can have at most 8 digits and 2 decimals")
            @Positive(message = "MRP must be positive") BigDecimal> mrp;

    private Optional<Long> categoryId;

    /**
     * Its big unit ("CART", "CS", "BAG", "BOX") and the pieces in one (2 or more, whole): both or
     * neither. Left out = keep, sent as null = clear, as the fields above.
     */
    private Optional<@Size(max = 20) String> packUnit;
    private Optional<@Positive(message = "Pieces in the big unit must be more than 0")
            @Digits(integer = 9, fraction = 0, message = "Pieces in the big unit must be a whole number") BigDecimal> packSize;
    /** The big unit's own price (Rs 100 for a box of 24): left out = keep, null = 24 × the selling price. */
    private Optional<@Positive(message = "The box price must be more than 0")
            @Digits(integer = 8, fraction = 2, message = "A price can have at most 8 digits and 2 decimals") BigDecimal> packPrice;

    /** The firm's own columns' values, by column key (FirmColumnsService): left out = keep; empty = clear. */
    private java.util.Map<String, String> extra;

    @ValidQuantity(signed = true)
    private BigDecimal stockQuantity;
    @ValidQuantity(signed = true)
    private BigDecimal lowStockThreshold;

    // Trimmed, then at most 20 characters (checked in ProductService); blank is PC.
    @Size(max = 100)
    private String unit;

    /**
     * Optional list of supplier ids this product is sourced from. Replaces the
     * existing set on update. Null means "leave unchanged"; an empty list means
     * "clear all supplier associations".
     */
    @Size(max = ProductService.MAX_SUPPLIERS, message = "A product can have at most " + ProductService.MAX_SUPPLIERS + " suppliers")
    private List<Long> supplierIds;

    /** The value of an optional field, null when it was left out or sent as null. */
    public static <T> T valueOf(Optional<T> field) {
        return field != null ? field.orElse(null) : null;
    }
}
