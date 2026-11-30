package com.server.dto.auth;

import jakarta.validation.constraints.NotNull;
import lombok.Data;

@Data
public class UpdateStatusRequest {

    @NotNull(message = "active flag is required")
    private Boolean active;
}
