package com.server.dto.purchaseplan;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;
import lombok.Data;

import java.util.List;

/** Several plans saved together ("Suggest from Low Stock"). */
@Data
public class PurchasePlanBulkRequest {

    /** Most plans one request may add. */
    public static final int MAX_PLANS = 500;

    @NotEmpty(message = "Choose at least one product")
    @Size(max = MAX_PLANS, message = "At most " + MAX_PLANS + " plans can be added at once")
    private List<@Valid PurchasePlanRequest> plans;
}
