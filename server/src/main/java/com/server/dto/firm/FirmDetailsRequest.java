package com.server.dto.firm;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Data;

/**
 * A new firm's details, entered by its owner (also used to edit a firm still waiting to start).
 * No web address: only the Munim team sets one (admin console, 30 Oct 2026), and once set it
 * never changes. One sent by an older app is ignored.
 */
@Data
public class FirmDetailsRequest {

    @NotBlank(message = "Firm name is required")
    @Size(max = 150, message = "Firm name must be at most 150 characters")
    private String name;

    @Size(max = 15, message = "Phone must be at most 15 characters")
    private String phone;

    @Size(max = 300, message = "Address must be at most 300 characters")
    private String address;

    @Size(max = 20, message = "GSTIN must be at most 20 characters")
    private String gstNumber;
}
