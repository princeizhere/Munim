package com.server.dto.purchase;

import com.server.util.ValidQuantity;
import jakarta.validation.Valid;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import com.fasterxml.jackson.annotation.JsonIgnore;
import lombok.Data;
import java.math.BigDecimal;

/**
 * One line of a purchase: an existing product ({@code productId}), or a product the firm doesn't
 * have yet ({@code newProduct}, from a supplier bill: owner, 3 Nov 2026), made with the purchase.
 */
@Data
public class PurchaseItemRequest {

    private Long productId;

    /** A product to add with this purchase, in place of {@code productId}. */
    @Valid
    private NewProduct newProduct;

    @NotNull(message = "Quantity is required")
    @ValidQuantity
    private BigDecimal quantity;

    /**
     * Optional (owner, 19 Nov 2026): a line may come in with no cost. It then counts as Rs 0 in the
     * purchase's total, and a product it makes has no cost price (never Rs 0).
     */
    @Positive
    @Digits(integer = 8, fraction = 2, message = "Cost price can have at most 8 digits and 2 decimals")
    private BigDecimal costPrice;

    /**
     * Optional: the line's amount as printed on the supplier's bill it was read from (Update
     * Inventory's review). Its cost is that amount ÷ qty to the paisa, so qty × cost can be a few
     * paise off the bill (13 paise on DDS 2289): the amount is the line's total when it's within
     * that rounding ({@link com.server.util.Quantities#billedTotal}), else qty × cost as always.
     */
    @Positive(message = "Amount must be positive")
    @Digits(integer = 10, fraction = 2, message = "Amount can have at most 10 digits and 2 decimals")
    private BigDecimal amount;

    /** Optional: the line's MRP, set on its product (a new one, or an existing one whose MRP differs). */
    @Positive(message = "MRP must be positive")
    @Digits(integer = 8, fraction = 2, message = "MRP can have at most 8 digits and 2 decimals")
    private BigDecimal mrp;

    /**
     * Optional: the pieces in one billed unit when the line is in cases (2 CS of 24: 24), so its sale
     * and cost prices are checked against MRP × pack instead of the MRP (owner, 14 Nov 2026).
     */
    @Min(value = 2, message = "A pack has at least 2 pieces")
    @Max(value = 9999, message = "A pack has at most 9999 pieces")
    private Integer pack;

    /**
     * Optional: the big unit the line was bought in ("CART", "CS", "BAG") and the pieces in one (180),
     * as read from the bill (the line itself is in pieces): kept on its product when it has none, so
     * "1 carton" bills 180 pieces (owner, 15 Nov 2026). Both or neither.
     */
    @Size(max = 20)
    private String caseUnit;

    @Min(value = 2, message = "A big unit has at least 2 pieces")
    @Max(value = 1_000_000, message = "A big unit has at most 10,00,000 pieces")
    private Integer caseSize;

    /** Optional, for a product the firm has: its new selling price, set when it differs (a new one's is in newProduct). */
    @Positive(message = "Selling price must be positive")
    @Digits(integer = 8, fraction = 2, message = "Selling price can have at most 8 digits and 2 decimals")
    private BigDecimal sellingPrice;

    /**
     * Optional: the godown this line's goods go into (owner, 10 Nov 2026: each product of a bill may
     * go to a different godown); null = the purchase's.
     */
    private Long warehouseId;

    /**
     * Optional, for a product the firm has: its category (the firm's of that name in any capitals, or
     * added) and company, set when they differ, as the MRP and selling price are. Blank leaves it as it is.
     */
    @Size(max = 200)
    private String category;

    @Size(max = 200)
    private String company;

    /**
     * The firm's own Products columns' values read from the bill for this line (column key to value,
     * owner, 22 Nov 2026): each one set on the product, new or existing, so the latest bill updates it;
     * a column left out or empty keeps the product's own. A value that doesn't fit its column is skipped.
     */
    @Size(max = 10)
    private java.util.Map<String, String> extra;

    /** Exactly one of the two: a product the firm has, or a new one. */
    @JsonIgnore
    @AssertTrue(message = "Each line needs a product, or a new product's name")
    public boolean isOneProduct() {
        return (productId != null) != (newProduct != null);
    }

    /** A product made from a bill line: its name, unit, (optional) selling price, category and company; its cost is the line's. */
    @Data
    public static class NewProduct {
        @NotBlank(message = "Product name is required")
        @Size(max = 200, message = "A product name can be at most 200 characters")
        private String name;

        // Trimmed, then at most 20 characters (checked in PurchaseService); blank is PC.
        @Size(max = 100)
        private String unit;

        /** Optional: without it the product is saved needing its selling price before it's sold. */
        @Positive(message = "Selling price must be positive")
        @Digits(integer = 8, fraction = 2, message = "Selling price can have at most 8 digits and 2 decimals")
        private BigDecimal sellingPrice;

        // Optional, as on the Products page: trimmed, then at most 100 characters each (checked in
        // PurchaseService); blank is none. The category is the firm's of that name, or added.
        @Size(max = 200)
        private String category;

        @Size(max = 200)
        private String company;
    }
}
