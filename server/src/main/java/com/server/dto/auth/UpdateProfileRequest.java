package com.server.dto.auth;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Data;

/**
 * Self-service profile update from the Settings page: personal details only (firm
 * details: {@code PUT /api/v1/shop}). A new email or mobile number needs the current password.
 */
@Data
public class UpdateProfileRequest {

    @NotBlank(message = "Name is required")
    @Size(max = 100, message = "Name must be at most 100 characters")
    private String name;

    @NotBlank(message = "Email is required")
    @Email(message = "Email must be valid")
    @Size(max = 150, message = "Email must be at most 150 characters")
    private String email;

    @Size(max = 15, message = "Phone must be at most 15 characters")
    private String phone;

    /** Needed only when the email or phone changes. */
    private String currentPassword;
}
