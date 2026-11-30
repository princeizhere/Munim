package com.server.dto.auth;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Data;

@Data
public class LoginRequest {

    @NotBlank(message = "Email is required")
    @Email(message = "Invalid email format")
    private String email;

    // New passwords are at most 72 bytes (ValidPassword); sign-in leaves room for an older one.
    @NotBlank(message = "Password is required")
    @Size(max = 128, message = "Password is too long")
    private String password;

    /**
     * The 6-digit code from the authenticator app, or a recovery code: only for an account with
     * two-step sign-in on (the Munim admin's, TwoStepService). Left out until the server asks for it.
     */
    @Size(max = 64, message = "That code is too long")
    private String code;
}
