package com.server.dto.bill;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;

/**
 * One line item extracted from a bill image, optionally resolved to a catalog product.
 * `productId` and `matchedName` are non-null when the parsed text matched a product
 * already in the shop's catalog; otherwise the user must pick/create one in the UI.
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class ParsedBillItem {
    private String parsedName;     // raw name as printed on the bill
    private BigDecimal quantity;
    private BigDecimal unitPrice;  // read from the photo; null when it had no readable price
    private Long productId;        // null if no catalog match found
    private String matchedName;    // null if no catalog match found
    /**
     * Only when the photo had no price: the matched product's cost price (never its
     * selling price), for the screen to offer as a suggestion marked as such. Null when
     * there's no match or no cost price.
     */
    private BigDecimal suggestedUnitPrice;
    /** The matched product's selling price, for a sale bill made from the photo. Null when no match. */
    private BigDecimal sellingPrice;
}
