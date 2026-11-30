package com.server.security;

/**
 * Fine-grained permissions used for role-based access control.
 * <p>
 * Each constant's {@link #name()} is granted to the authenticated user as a
 * Spring Security authority (see {@link JwtAuthFilter}) and referenced in URL
 * authorization rules ({@code SecurityConfig}) and method security
 * ({@code @PreAuthorize}). The single source of truth mapping roles to the
 * permissions they hold lives in {@link RolePermissions}.
 */
public enum Permission {

    BILLING_CREATE,
    BILLS_VIEW,
    BILLS_MANAGE,
    /** Permanently delete a bill (stock restored). Owner and Manager only. */
    BILLS_DELETE,
    /**
     * Set a price on a bill (decided 27 Oct 2026): bill a catalogue product at a price other than
     * its selling price, give a discount, or bill an item that isn't in the catalogue. Owner and
     * Manager only, the same two who change catalogue prices (PRODUCTS_MANAGE).
     */
    BILLING_PRICE_CHANGE,

    PRODUCTS_VIEW,
    PRODUCTS_MANAGE,

    INVENTORY_VIEW,
    INVENTORY_MANAGE,

    PURCHASES_VIEW,
    PURCHASES_MANAGE,

    CUSTOMERS_VIEW,
    CUSTOMERS_MANAGE,
    /**
     * Edit or delete a customer's opening due (a paper bill from Import Dues) that was read or
     * typed wrong (decided 27 Oct 2026). Owner and Manager only.
     */
    DUES_CORRECT,

    SUPPLIERS_VIEW,
    SUPPLIERS_MANAGE,


    SETTINGS_MANAGE,

    /**
     * Platform-level administration across ALL shops — merchants, subscriptions,
     * plans and billing. Held only by the {@code SUPER_ADMIN} role and never by
     * any shop-scoped role. Gates the {@code /api/v1/admin/**} console.
     */
    PLATFORM_ADMIN,

    /**
     * Staff (People): add people and manage their access (decided 27 Oct 2026). Granted by
     * {@link JwtAuthFilter}, never through a role: to anyone who owns a firm (all their people),
     * and to anyone who is a Manager in a firm they can open (that firm's people only, see
     * {@code PeopleService}).
     */
    STAFF_MANAGE,

    /**
     * The request has a valid selected firm. Granted by {@link JwtAuthFilter} only
     * on firm routes, never through a role. Every firm route requires it.
     */
    FIRM_MEMBER
}
