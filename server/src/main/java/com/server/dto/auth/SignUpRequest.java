package com.server.dto.auth;

import com.server.util.ValidPassword;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.Data;

/**
 * Sign up: the owner's details and their first firm's, typed in by anyone (no invite, no approval).
 * The account and the firm are made at once and the person is signed in.
 */
@Data
public class SignUpRequest {

    @NotBlank(message = "Enter your name")
    @Size(max = 100, message = "Your name must be at most 100 characters")
    private String name;

    @NotBlank(message = "Enter your email")
    @Email(message = "Enter a valid email")
    @Size(max = 150, message = "Your email must be at most 150 characters")
    private String email;

    /** Optional: a 10-digit Indian mobile number. */
    @Pattern(regexp = "^$|^[6-9][0-9]{9}$", message = "Enter a 10-digit mobile number")
    private String phone;

    @NotBlank(message = "Choose a password")
    @ValidPassword
    private String password;

    @NotBlank(message = "Enter your shop's name")
    @Size(max = 150, message = "The shop's name must be at most 150 characters")
    private String shopName;

    @Size(max = 300, message = "The address must be at most 300 characters")
    private String address;
}
