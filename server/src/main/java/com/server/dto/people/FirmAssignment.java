package com.server.dto.people;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/** One firm a person may open, and their role in it. */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class FirmAssignment {

    @NotNull(message = "Choose a firm")
    private Long shopId;

    @NotBlank(message = "Choose a role")
    private String role;
    /** One of the owner's own roles (role CUSTOM); with it the role is CUSTOM whatever {@link #role} says. */
    private Long customRoleId;

    public FirmAssignment(Long shopId, String role) {
        this(shopId, role, null);
    }
}
