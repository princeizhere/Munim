package com.server.model;

/**
 * Role a member holds in one firm.
 * <p>
 * The firm's <b>main owner</b> (whoever made it) is {@code shops.owner_user_id}, never a membership.
 * Since 16 Nov 2026 a firm can have more owners (owner's request): members with {@link #OWNER}, who
 * may do everything in the firm the main owner can, but can't remove the main owner, and the firm's
 * plan and payments stay the main owner's. {@link #CUSTOM} is one of the owner's own roles
 * ({@link StaffRole}, named on the membership's {@code custom_role_id}).
 */
public enum FirmRole {
    OWNER, MANAGER, CASHIER, INVENTORY_MANAGER, ACCOUNTANT, CUSTOM;

    /** The matching {@link User.Role}, which {@code RolePermissions} maps to permissions. */
    public User.Role toRole() {
        return User.Role.valueOf(name());
    }

    /** Parses a role name; SUPER_ADMIN and unknown values are refused (null). */
    public static FirmRole parse(String value) {
        if (value == null) return null;
        try {
            return FirmRole.valueOf(value.trim().toUpperCase());
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
