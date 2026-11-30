package com.server.dto.access;

import com.server.util.ValidPassword;
import jakarta.validation.constraints.NotBlank;
import lombok.Data;

/** Choosing a password from a one-time link. */
@Data
public class SetPasswordRequest {

    @NotBlank
    private String token;

    @NotBlank(message = "Choose a password")
    @ValidPassword
    private String password;
}
