package com.server.dto.supplier;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Data;

@Data
public class SupplierRequest {

    @NotBlank(message = "Supplier name is required")
    @Size(max = 150)
    private String name;

    @Size(max = 15)
    private String phone;

    @Size(max = 20)
    private String gstin;

    @Size(max = 200)
    private String company;

    /** The firm's own columns' values, by column key (FirmColumnsService): left out = keep; empty = clear. */
    private java.util.Map<String, String> extra;
}
