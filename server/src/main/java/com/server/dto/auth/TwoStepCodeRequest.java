package com.server.dto.auth;

import jakarta.validation.constraints.Size;
import lombok.Data;

/** A code typed in the admin console's two-step card: the authenticator's 6 digits, or a recovery code. */
@Data
public class TwoStepCodeRequest {

    @Size(max = 64, message = "That code is too long")
    private String code;
}
