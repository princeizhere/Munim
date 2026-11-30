package com.server.dto.people;

import com.server.util.ValidPassword;
import jakarta.validation.constraints.NotBlank;
import lombok.Data;

@Data
public class SetPasswordRequest {

    @NotBlank(message = "Password is required")
    @ValidPassword
    private String password;
}
