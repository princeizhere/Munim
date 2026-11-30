package com.server.dto.auth;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Data;

/** The selected firm's details, edited by its owner in Settings. */
@Data
public class UpdateShopRequest {

    @NotBlank(message = "Shop name is required")
    @Size(max = 150, message = "Shop name must be at most 150 characters")
    private String name;

    @Size(max = 300, message = "Address must be at most 300 characters")
    private String address;

    @Size(max = 15, message = "Shop phone must be at most 15 characters")
    private String phone;

    @Size(max = 20, message = "GSTIN must be at most 20 characters")
    private String gstNumber;

    /** Terms printed at the foot of every bill; empty for none. */
    @Size(max = 500, message = "Bill terms must be at most 500 characters")
    private String billTerms;

    /** Round bills to the nearest rupee; null leaves it as it is. */
    private Boolean roundOffBills;

    /** Bill without checking stock (it may go below 0); null leaves it as it is. */
    private Boolean billWithoutStock;
}
