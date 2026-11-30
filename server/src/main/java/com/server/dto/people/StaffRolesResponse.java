package com.server.dto.people;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;

import java.util.List;

/**
 * Everything Staff needs to give and keep roles: the owner's own roles, what each built-in role
 * may do (to start a new role from), and, for each firm the caller gives roles in, whose it is and
 * whether they may make someone its owner.
 */
@Data
@AllArgsConstructor
@Builder
public class StaffRolesResponse {
    private List<Role> roles;
    private List<BuiltIn> builtIn;
    private List<Firm> firms;
    /** The owners whose roles the caller may make and change (their own account, or the firms they co-own). */
    private List<Long> editableOwners;

    @Data
    @AllArgsConstructor
    @Builder
    public static class Role {
        private Long id;
        private String name;
        private List<String> permissions;
        /** The main owner whose firms use it. */
        private Long ownerId;
        /** How many people have it, in firms that aren't removed. */
        private int people;
        private boolean editable;
    }

    @Data
    @AllArgsConstructor
    @Builder
    public static class BuiltIn {
        private String role;
        private List<String> permissions;
    }

    @Data
    @AllArgsConstructor
    @Builder
    public static class Firm {
        private Long shopId;
        private Long ownerId;
        private boolean canGiveOwner;
    }
}
