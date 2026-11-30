package com.server.dto.auth;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;

import java.util.List;

/** One firm the signed-in person can reach, for the firm switcher. */
@Data
@AllArgsConstructor
@Builder
public class FirmAccessResponse {
    private Long id;
    private String name;
    private String logoUrl;
    /** Web address label (giriraj-agency), or null until it has one. */
    private String subdomain;
    /** OWNER, or the person's role in this firm (CUSTOM: one of the owner's own roles, named in {@link #roleName}). */
    private String role;
    /** An own role's name ("Delivery Boy"); null for the built-in roles. */
    private String roleName;
    /**
     * With OWNER: true for the owner who made the firm (its plan and payments are theirs), false for
     * another owner. Null for every other role.
     */
    private Boolean mainOwner;
    /** ACTIVE | SUSPENDED */
    private String status;
    /** Whether it can be opened and used right now. */
    private boolean open;
    /** What the person may do in this firm. */
    private List<String> permissions;
}
