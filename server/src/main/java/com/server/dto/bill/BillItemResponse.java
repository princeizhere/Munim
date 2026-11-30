package com.server.dto.bill;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import java.math.BigDecimal;

@Data
@AllArgsConstructor
@Builder
public class BillItemResponse {
    private Long id;
    private Long productId;
    private String productName;
    private BigDecimal quantity;
    /** The unit the line was billed in ("kg", "bag"); null when it has none. */
    private String unit;
    private BigDecimal unitPrice;
    /** The product's MRP as it is now (null: none, or a typed-in line), shown after its name: "Kit Kat 10/-". */
    private BigDecimal mrp;
    private BigDecimal totalPrice;
    /** Packed at the shop: its stock came out of the firm's Shop (inside the app only; never printed or shared). */
    private Boolean fromShop;
    /** Units already returned by the customer. */
    private BigDecimal returnedQuantity;
    /** Pieces in one box for a line billed by the box ("2 BOX" of 24); null for a line by the piece. */
    private BigDecimal packSize;
}
