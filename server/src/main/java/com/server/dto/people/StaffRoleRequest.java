package com.server.dto.people;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.Data;

import java.util.List;

/** An own role: its name and the permissions ticked. {@code ownerId}: whose firms, when the caller looks after more than one owner's. */
@Data
public class StaffRoleRequest {
    @NotBlank(message = "Give the role a name")
    @Size(max = 30, message = "A role's name can be at most 30 characters")
    private String name;
    @NotNull(message = "Tick what the role may do")
    private List<String> permissions;
    private Long ownerId;
}
