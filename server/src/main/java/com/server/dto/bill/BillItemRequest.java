package com.server.dto.bill;

import com.server.util.ValidQuantity;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.Data;
import java.math.BigDecimal;

@Data
public class BillItemRequest {

    // Null for a custom / free-text line item — in that case customName + unitPrice
    // are required (validated in BillService). Non-null for a catalog product.
    private Long productId;

    // Display name for a custom line item (product not in the catalog). At most bill_items.product_name's 200.
    @Size(max = 200, message = "An item's name can be at most 200 characters")
    private String customName;

    // A custom line's unit ("kg", "bag"), optional: trimmed, at most 20 characters, blank is none.
    // A catalogue line always takes its product's unit, so this is ignored there.
    private String unit;

    @NotNull(message = "Quantity is required")
    @ValidQuantity
    private BigDecimal quantity;

    // Ticked "packed at shop" (30 Oct 2026): the line's stock comes out of the firm's Shop and it counts
    // as loaded at once. False: from a godown, as before. Left out: false on a new bill; on an edit, the
    // product's line stays where it was (older apps send none). Ignored on a custom line (no stock).
    private Boolean fromShop;

    // Billed by the box (16 Nov 2026): the quantity is boxes of the product's box size (1 BOX = 24 PC),
    // at its box price unless a price is given; stock goes down in pieces. Refused for a product with no
    // box size. Ignored on a custom line.
    private Boolean inPacks;

    // Required for custom items; overrides product selling price otherwise. At most Rs 9,99,99,999.99 (numeric(10,2)).
    @Digits(integer = 8, fraction = 2, message = "A price can have at most 8 digits and 2 decimals")
    private BigDecimal unitPrice;
}
