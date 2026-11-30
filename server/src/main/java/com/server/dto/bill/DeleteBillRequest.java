package com.server.dto.bill;

import lombok.Data;

/**
 * Deleting a bill: why (required, 30 Oct 2026, the owner: "it should be a mandatory box which must
 * be filled"). Kept with the deleted bill. BillService#delete checks it: 3 to 300 characters once
 * trimmed.
 */
@Data
public class DeleteBillRequest {
    private String reason;
}
