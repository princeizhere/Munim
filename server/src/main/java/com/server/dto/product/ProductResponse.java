package com.server.dto.product;

import com.fasterxml.jackson.annotation.JsonInclude;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import java.math.BigDecimal;
import java.util.List;

@Data
@AllArgsConstructor
@Builder
public class ProductResponse {
    private Long id;
    private String name;
    private String barcode;
    private String company;
    private BigDecimal sellingPrice;
    private BigDecimal wholesalePrice;
    private BigDecimal costPrice;
    /** The MRP printed on the pack; null when not set. */
    private BigDecimal mrp;
    /** Its big unit ("CART") and the pieces in one (180); both null when it has none. */
    private String packUnit;
    private BigDecimal packSize;
    /** The big unit's own price; null: the pieces × the selling price. */
    private BigDecimal packPrice;
    /** The firm's own columns' values, by column key; null when none. */
    private java.util.Map<String, String> extra;
    private Long categoryId;
    private String categoryName;
    private Long shopId;
    private BigDecimal stockQuantity;
    private BigDecimal lowStockThreshold;
    private String unit;
    private Boolean isActive;
    private Boolean incomplete;
    /** Suppliers this product is sourced from (many-to-many). Empty when none. */
    private List<SupplierMini> suppliers;
    /**
     * When it was last bought (cancelled purchases don't count). Only the Inventory list
     * (GET /inventory) fills it; left out of the JSON elsewhere and when never bought.
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    private String lastPurchasedAt;
    /**
     * Its stock in the one warehouse the Inventory list was asked for (GET /inventory?warehouseId=);
     * left out of the JSON elsewhere.
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    private BigDecimal warehouseQuantity;
}
