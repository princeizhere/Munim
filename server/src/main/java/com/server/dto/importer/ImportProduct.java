package com.server.dto.importer;

import java.math.BigDecimal;
import java.util.List;

/**
 * A product read from a Tally or Busy file, with its opening stock per godown. No selling
 * price means it's added as a draft, to be priced before billing (as a PDF import does).
 */
public record ImportProduct(
        String name,
        String category,
        String unit,
        BigDecimal sellingPrice,
        BigDecimal costPrice,
        String company,
        List<ImportStock> stock,
        String from,
        /** The MRP read for it, if any: "Kit Kat" at 10 and at 50 are two products (15 Nov 2026). */
        BigDecimal mrp) {

    public ImportProduct(String name, String category, String unit, BigDecimal sellingPrice, BigDecimal costPrice,
                         String company, List<ImportStock> stock, String from) {
        this(name, category, unit, sellingPrice, costPrice, company, stock, from, null);
    }
}
