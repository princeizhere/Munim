package com.server.dto.purchase;

import com.server.util.ValidAmount;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.Data;
import java.math.BigDecimal;
import java.util.List;

@Data
public class CreatePurchaseRequest {

    @NotNull(message = "Supplier ID is required")
    private Long supplierId;

    @NotEmpty(message = "Purchase must have at least one item")
    @Size(max = 500, message = "A purchase can have at most 500 items")
    @Valid
    private List<PurchaseItemRequest> items;

    @ValidAmount
    private BigDecimal paidAmount;
    /**
     * The bill's charges beyond its lines: carting, tax, round-off (13 Nov 2026), so the purchase's
     * total and the supplier's due are the bill's grand total. Negative for a discount on the whole
     * bill. Optional.
     */
    @ValidAmount
    private BigDecimal otherCharges;
    /** How the paid amount was paid: CASH, UPI or BANK. Optional (left unrecorded when omitted). */
    private String paymentMode;
    @Size(max = 500, message = "Note can be at most 500 characters")
    private String notes;
    /** Optional supplier-side invoice reference (printed on the paper bill). At most purchases.supplier_reference's 64. */
    @Size(max = 64, message = "Supplier's bill no. can be at most 64 characters")
    private String supplierReference;
    /** Optional plan ids to mark as fulfilled atomically when this purchase is saved. */
    @Size(max = 500, message = "A purchase can fulfil at most 500 plans")
    private List<Long> fulfillsPlanIds;

    /** Warehouse the goods are received into; null = the shop's default. */
    private Long warehouseId;

    /**
     * Client-generated id for this save, as for bills. Retrying with the same id (after a
     * timeout or dropped reply) returns the purchase already saved instead of recording
     * the stock and the supplier's due a second time.
     */
    @Pattern(regexp = "[A-Za-z0-9-]{8,64}", message = "Invalid request id")
    private String clientRequestId;
}
