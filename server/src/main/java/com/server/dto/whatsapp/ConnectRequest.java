package com.server.dto.whatsapp;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.Data;

/**
 * What Embedded Signup gave the browser: the code (30 seconds to live) and, from its message
 * event, the WhatsApp account and number ids. {@code coexistence}: the number stays on the WhatsApp
 * Business app. {@code pin}: the number's existing two-step verification PIN, when it has one.
 */
@Data
public class ConnectRequest {

    @NotBlank(message = "Meta's sign-in code is missing. Connect again.")
    @Size(max = 2000)
    private String code;

    @Size(max = 40)
    @Pattern(regexp = "^[0-9]*$", message = "Invalid WhatsApp account id")
    private String wabaId;

    @Size(max = 40)
    @Pattern(regexp = "^[0-9]*$", message = "Invalid phone number id")
    private String phoneNumberId;

    @Size(max = 40)
    @Pattern(regexp = "^[0-9]*$", message = "Invalid business id")
    private String businessId;

    private boolean coexistence;

    @Pattern(regexp = "^([0-9]{6})?$", message = "The two-step verification PIN is 6 digits")
    private String pin;
}
