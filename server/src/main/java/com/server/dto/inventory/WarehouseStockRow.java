package com.server.dto.inventory;

import lombok.AllArgsConstructor;
import lombok.Data;
import java.math.BigDecimal;

/** Quantity of one product in one warehouse. */
@Data
@AllArgsConstructor
public class WarehouseStockRow {
    private Long productId;
    private Long warehouseId;
    private BigDecimal quantity;
}
