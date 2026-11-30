package com.server.security;

import com.server.model.User.Role;

import java.util.EnumMap;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Single source of truth mapping each {@link Role} to the {@link Permission}s it
 * holds. Used by {@link JwtAuthFilter} to grant authorities and by
 * {@code AuthService} to expose the current user's permissions to the frontend.
 */
public final class RolePermissions {

    private RolePermissions() {
    }

    private static final Map<Role, Set<Permission>> MAP = new EnumMap<>(Role.class);

    /**
     * Permissions that belong to the account or the request, not to a role in a
     * firm. No firm role ever holds them; JwtAuthFilter grants them itself.
     */
    public static final Set<Permission> ACCOUNT_LEVEL = EnumSet.of(
            Permission.PLATFORM_ADMIN, Permission.STAFF_MANAGE, Permission.FIRM_MEMBER);

    static {
        // Platform super admin — ONLY the platform console, none of the shop
        // permissions (they are dashboards-only and never act inside a shop).
        MAP.put(Role.SUPER_ADMIN, EnumSet.of(Permission.PLATFORM_ADMIN));

        // Shop Owner — every firm permission, but none of the account-level ones.
        MAP.put(Role.OWNER, EnumSet.complementOf(EnumSet.copyOf(ACCOUNT_LEVEL)));

        // NOTE: the Owner and a Manager have the same permissions in a firm (decided
        // 27 Oct 2026), except for what stays the Owner's alone: settings (SETTINGS_MANAGE:
        // firm details and logo, godowns; its routes also need the
        // OWNER role, so granting it elsewhere opens nothing). Staff is STAFF_MANAGE,
        // account-level: the Owner's, and a Manager's in the firms where they're Manager (PeopleService).
        // Prices are the Owner's and a Manager's alone: PRODUCTS_MANAGE in the catalogue,
        // BILLING_PRICE_CHANGE on a bill. Correcting a customer's opening due
        // (DUES_CORRECT) is the Owner's and a Manager's too, not the Accountant's.

        // Manager / Admin — everything in the firm but the Owner-only list above.
        MAP.put(Role.MANAGER, EnumSet.of(
                Permission.BILLING_CREATE, Permission.BILLS_VIEW, Permission.BILLS_MANAGE, Permission.BILLS_DELETE,
                Permission.BILLING_PRICE_CHANGE,
                Permission.PRODUCTS_VIEW, Permission.PRODUCTS_MANAGE,
                Permission.INVENTORY_VIEW, Permission.INVENTORY_MANAGE,
                Permission.PURCHASES_VIEW, Permission.PURCHASES_MANAGE,
                Permission.CUSTOMERS_VIEW, Permission.CUSTOMERS_MANAGE, Permission.DUES_CORRECT,
                Permission.SUPPLIERS_VIEW, Permission.SUPPLIERS_MANAGE
        ));

        // Cashier — billing, bills and read-only stock/customer lookup.
        MAP.put(Role.CASHIER, EnumSet.of(
                Permission.BILLING_CREATE, Permission.BILLS_VIEW,
                Permission.PRODUCTS_VIEW, Permission.INVENTORY_VIEW,
                Permission.CUSTOMERS_VIEW
        ));

        // Inventory / Stock Manager — stock and purchases; catalog and
        // suppliers are read-only.
        MAP.put(Role.INVENTORY_MANAGER, EnumSet.of(
                Permission.PRODUCTS_VIEW,
                Permission.INVENTORY_VIEW, Permission.INVENTORY_MANAGE,
                Permission.PURCHASES_VIEW, Permission.PURCHASES_MANAGE,
                Permission.SUPPLIERS_VIEW
        ));

        // Accountant / Finance — collections only: the Bills ledger and the
        // Customers book, nothing else. BILLS_MANAGE is what lets them record a
        // payment against a bill (it also permits cancelling one — the two share
        // a permission). No catalog, stock or purchases.
        MAP.put(Role.ACCOUNTANT, EnumSet.of(
                Permission.BILLS_VIEW, Permission.BILLS_MANAGE,
                Permission.CUSTOMERS_VIEW, Permission.CUSTOMERS_MANAGE
        ));

        // CUSTOM (the owner's own roles) holds nothing here: each one's permissions are its own
        // (StaffRole, through AccessCache.FirmAccess#permissionNames).

        // (A read-only Viewer role was removed on 31 Oct 2026; data.sql took its memberships away.)
    }

    /**
     * What the owner's own roles ({@link Role#CUSTOM}, owner 16 Nov 2026) may hold: every firm permission
     * but Settings, which stays the owners' (its routes also need the OWNER role). Staff is
     * account-level, never a firm role's.
     */
    public static final Set<Permission> CUSTOM_ALLOWED = EnumSet.of(
            Permission.BILLING_CREATE, Permission.BILLING_PRICE_CHANGE,
            Permission.BILLS_VIEW, Permission.BILLS_MANAGE, Permission.BILLS_DELETE,
            Permission.PRODUCTS_VIEW, Permission.PRODUCTS_MANAGE,
            Permission.INVENTORY_VIEW, Permission.INVENTORY_MANAGE,
            Permission.PURCHASES_VIEW, Permission.PURCHASES_MANAGE,
            Permission.SUPPLIERS_VIEW, Permission.SUPPLIERS_MANAGE,
            Permission.CUSTOMERS_VIEW, Permission.CUSTOMERS_MANAGE, Permission.DUES_CORRECT);

    /**
     * An own role's permissions as kept: only allowed ones, each with what it needs (managing implies
     * seeing; deleting bills needs managing them; prices on a bill need billing; correcting opening
     * dues needs managing customers; billing needs to see products and customers). Unknown names
     * are dropped. Sorted, so the same choice is always saved the same way.
     */
    public static List<String> normalizeCustom(java.util.Collection<String> names) {
        Set<Permission> p = EnumSet.noneOf(Permission.class);
        if (names != null) {
            for (String n : names) {
                if (n == null) continue;
                try {
                    Permission perm = Permission.valueOf(n.trim());
                    if (CUSTOM_ALLOWED.contains(perm)) p.add(perm);
                } catch (IllegalArgumentException ignored) {
                    // Not a permission: dropped.
                }
            }
        }
        if (p.contains(Permission.BILLS_DELETE)) p.add(Permission.BILLS_MANAGE);
        if (p.contains(Permission.BILLING_PRICE_CHANGE)) p.add(Permission.BILLING_CREATE);
        if (p.contains(Permission.DUES_CORRECT)) p.add(Permission.CUSTOMERS_MANAGE);
        if (p.contains(Permission.BILLING_CREATE)) {
            p.add(Permission.PRODUCTS_VIEW);
            p.add(Permission.CUSTOMERS_VIEW);
        }
        if (p.contains(Permission.BILLS_MANAGE)) p.add(Permission.BILLS_VIEW);
        if (p.contains(Permission.PRODUCTS_MANAGE)) p.add(Permission.PRODUCTS_VIEW);
        if (p.contains(Permission.INVENTORY_MANAGE)) p.add(Permission.INVENTORY_VIEW);
        if (p.contains(Permission.PURCHASES_MANAGE)) p.add(Permission.PURCHASES_VIEW);
        if (p.contains(Permission.SUPPLIERS_MANAGE)) p.add(Permission.SUPPLIERS_VIEW);
        if (p.contains(Permission.CUSTOMERS_MANAGE)) p.add(Permission.CUSTOMERS_VIEW);
        return p.stream().map(Enum::name).sorted().toList();
    }

    /** An own role's saved permissions ({@code csv}, as StaffRole keeps them), only allowed ones. */
    public static List<String> customPermissionNames(String csv) {
        if (csv == null || csv.isBlank()) return List.of();
        return normalizeCustom(List.of(csv.split(",")));
    }

    public static Set<Permission> forRole(Role role) {
        return MAP.getOrDefault(role, EnumSet.noneOf(Permission.class));
    }

    /** Permission names (sorted) for the given role — used as granted authorities. */
    public static List<String> permissionNames(Role role) {
        return forRole(role).stream().map(Enum::name).sorted().toList();
    }

    /** Permission names a role holds inside a firm (never an account-level one). */
    public static List<String> firmPermissionNames(Role role) {
        if (role == null || role == Role.SUPER_ADMIN) return List.of();
        return forRole(role).stream().filter(p -> !ACCOUNT_LEVEL.contains(p)).map(Enum::name).sorted().toList();
    }
}
