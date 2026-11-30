package com.server.dto.customer;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Data;

@Data
public class CustomerRequest {

    @NotBlank(message = "Customer name is required")
    @Size(max = 150)
    private String name;

    @Size(max = 15)
    private String phone;

    @Size(max = 100)
    private String city;

    @Size(max = 500, message = "Note can be at most 500 characters")
    private String notes;

    /** The firm's own columns' values, by column key (FirmColumnsService): left out = keep; empty = clear. */
    private java.util.Map<String, String> extra;
}
