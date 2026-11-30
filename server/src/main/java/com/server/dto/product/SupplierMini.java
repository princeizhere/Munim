package com.server.dto.product;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;

/**
 * Lightweight supplier reference embedded in {@link ProductResponse} when a
 * product is sourced from one or more suppliers. Avoids pulling the full
 * SupplierResponse graph (with totals, payments, etc.) for every product row.
 */
@Data
@AllArgsConstructor
@Builder
public class SupplierMini {
    private Long id;
    private String name;
}
