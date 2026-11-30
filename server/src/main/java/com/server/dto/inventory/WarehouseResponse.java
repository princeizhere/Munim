package com.server.dto.inventory;

import com.fasterxml.jackson.annotation.JsonInclude;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;

@Data
@AllArgsConstructor
@Builder
public class WarehouseResponse {
    private Long id;
    private String name;
    private String address;
    /** Boolean wrappers keep the JSON names "isDefault"/"active". */
    private Boolean isDefault;
    private Boolean active;
    /** The firm's Shop (the counter's loose stock): never the default, never switched off or renamed. */
    private Boolean isShop;
    /** Number of products with stock here: only when asked for (Settings), left out of the JSON otherwise. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    private Long productCount;
}
