package com.server.dto.inventory;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Data;

@Data
public class WarehouseRequest {

    @NotBlank(message = "Warehouse name is required")
    @Size(max = 100, message = "Name must be at most 100 characters")
    private String name;

    @Size(max = 300, message = "Address must be at most 300 characters")
    private String address;

    /** Create only: make this the shop's default warehouse. */
    private Boolean makeDefault;
}
