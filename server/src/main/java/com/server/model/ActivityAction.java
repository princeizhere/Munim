package com.server.model;

/**
 * Every kind of entry in the activity log (who did what), with its area and the words
 * shown after the person's name: "Imran (Cashier) <b>created a bill</b>". The name is
 * what's stored in {@code audit_log.action}; never rename one that has been stored.
 */
public enum ActivityAction {
    // Bills
    BILL_CREATED(ActivityArea.BILLS, "created a bill"),
    BILL_EDITED(ActivityArea.BILLS, "edited a bill"),
    BILL_CANCELLED(ActivityArea.BILLS, "cancelled a bill"),
    BILL_DELETED(ActivityArea.BILLS, "deleted a bill"),
    BILL_RETURN(ActivityArea.BILLS, "took back goods on a bill"),
    BILL_SHARED(ActivityArea.BILLS, "shared a bill on WhatsApp"),
    // From the firm's own WhatsApp number (Cloud API). Automatic sends are by "Munim (automatic)".
    BILL_WHATSAPP_SENT(ActivityArea.BILLS, "sent a bill on WhatsApp from the firm's number"),
    BILL_WHATSAPP_FAILED(ActivityArea.BILLS, "couldn't deliver a bill on WhatsApp"),
    // Loading & Delivery: the bill's goods loaded into a vehicle, unloaded, delivered.
    BILL_COLUMNS_CHANGED(ActivityArea.BILLS, "changed the Bills columns"),

    // Payments
    BILL_PAYMENT(ActivityArea.PAYMENTS, "took a payment on a bill"),
    CUSTOMER_PAYMENT(ActivityArea.PAYMENTS, "took a payment from a customer"),
    // A bill moved to another customer, deleted or cancelled: what its customer paid on it became their lump sum
    // (1 Nov 2026). Logged on that customer, and on the one the bill went to.
    CUSTOMER_PAYMENT_MOVED(ActivityArea.PAYMENTS, "moved a payment off a bill"),
    SUPPLIER_PAYMENT(ActivityArea.PAYMENTS, "paid a supplier"),

    // Purchases
    PURCHASE_CREATED(ActivityArea.PURCHASES, "recorded a purchase"),
    PURCHASE_CANCELLED(ActivityArea.PURCHASES, "cancelled a purchase"),
    PURCHASE_PLAN_ADDED(ActivityArea.PURCHASES, "added to the purchase list"),
    PURCHASE_PLAN_EDITED(ActivityArea.PURCHASES, "edited the purchase list"),
    PURCHASE_PLAN_REMOVED(ActivityArea.PURCHASES, "removed from the purchase list"),

    // Stock
    STOCK_ADJUSTED(ActivityArea.STOCK, "adjusted stock"),
    STOCK_TRANSFER(ActivityArea.STOCK, "moved stock between godowns"),
    STOCK_COLUMNS_CHANGED(ActivityArea.STOCK, "changed the Inventory columns"),

    // Products
    PRODUCT_CREATED(ActivityArea.PRODUCTS, "added a product"),
    PRODUCT_EDITED(ActivityArea.PRODUCTS, "edited a product"),
    PRODUCT_DELETED(ActivityArea.PRODUCTS, "deleted a product"),
    PRODUCTS_IMPORTED(ActivityArea.PRODUCTS, "imported products"),
    PRODUCT_SUPPLIER_LINKED(ActivityArea.PRODUCTS, "linked a supplier to a product"),
    PRODUCT_SUPPLIER_UNLINKED(ActivityArea.PRODUCTS, "unlinked a supplier from a product"),
    CATEGORY_CREATED(ActivityArea.PRODUCTS, "added a category"),
    CATEGORY_RENAMED(ActivityArea.PRODUCTS, "renamed a category"),
    CATEGORY_DELETED(ActivityArea.PRODUCTS, "deleted a category"),
    // Columns on a list page: own columns added or deleted, columns renamed, hidden or moved (16 Nov 2026).
    PRODUCT_COLUMNS_CHANGED(ActivityArea.PRODUCTS, "changed the Products columns"),

    // Customers
    CUSTOMER_CREATED(ActivityArea.CUSTOMERS, "added a customer"),
    CUSTOMER_EDITED(ActivityArea.CUSTOMERS, "edited a customer"),
    CUSTOMERS_IMPORTED(ActivityArea.CUSTOMERS, "imported customers"),
    CUSTOMER_COLUMNS_CHANGED(ActivityArea.CUSTOMERS, "changed the Customers columns"),
    CUSTOMER_DUES_IMPORTED(ActivityArea.CUSTOMERS, "imported dues from photos"),
    // Add Due on the Customers page: one opening due typed in for one customer (25 Nov 2026).
    OPENING_DUE_ADDED(ActivityArea.CUSTOMERS, "added a due"),
    OPENING_DUE_EDITED(ActivityArea.CUSTOMERS, "edited an opening due"),
    OPENING_DUE_DELETED(ActivityArea.CUSTOMERS, "deleted an opening due"),
    // Munim's own, once per firm: older opening dues given OD- numbers (OpeningDueRenumbering, 30 Oct 2026).
    OPENING_DUES_RENUMBERED(ActivityArea.CUSTOMERS, "renumbered older opening dues"),
    // The customer themselves, on WhatsApp: STOP to the firm's number, then START (or "Send my bills").
    CUSTOMER_WHATSAPP_STOPPED(ActivityArea.CUSTOMERS, "stopped bills on WhatsApp"),
    CUSTOMER_WHATSAPP_RESUMED(ActivityArea.CUSTOMERS, "started bills on WhatsApp again"),
    // Older entries only, from while bills needed the customer's OK (messaging the firm counted as
    // it): the opt-in was removed on 30 Oct 2026. Kept so those entries still read right.
    CUSTOMER_WHATSAPP_OPTED_IN(ActivityArea.CUSTOMERS, "agreed to get bills on WhatsApp"),

    // Suppliers
    SUPPLIER_CREATED(ActivityArea.SUPPLIERS, "added a supplier"),
    SUPPLIER_EDITED(ActivityArea.SUPPLIERS, "edited a supplier"),
    // A supplier nothing was bought from or paid to, deleted by the owner (5 Nov 2026).
    SUPPLIER_DELETED(ActivityArea.SUPPLIERS, "deleted a supplier"),
    SUPPLIERS_IMPORTED(ActivityArea.SUPPLIERS, "imported suppliers"),
    SUPPLIER_COLUMNS_CHANGED(ActivityArea.SUPPLIERS, "changed the Suppliers columns"),



    // Settings
    FIRM_DETAILS_CHANGED(ActivityArea.SETTINGS, "changed the firm's details"),
    LOGO_CHANGED(ActivityArea.SETTINGS, "changed the firm's logo"),
    LOGO_REMOVED(ActivityArea.SETTINGS, "removed the firm's logo"),
    WAREHOUSE_CREATED(ActivityArea.SETTINGS, "added a godown"),
    WAREHOUSE_EDITED(ActivityArea.SETTINGS, "edited a godown"),
    WAREHOUSE_DEFAULT_CHANGED(ActivityArea.SETTINGS, "changed the default godown"),
    WAREHOUSE_ACTIVE_CHANGED(ActivityArea.SETTINGS, "switched a godown on or off"),
    WHATSAPP_CONNECTED(ActivityArea.SETTINGS, "connected the firm's WhatsApp number"),
    WHATSAPP_DISCONNECTED(ActivityArea.SETTINGS, "disconnected the firm's WhatsApp number"),
    WHATSAPP_SETTINGS_CHANGED(ActivityArea.SETTINGS, "changed WhatsApp bill sending"),
    // WhatsApp's (Meta's) own news about the number or the bill template, logged as "WhatsApp".
    WHATSAPP_STATUS_CHANGED(ActivityArea.SETTINGS, "updated the firm's WhatsApp number"),

    // Staff
    STAFF_ADDED(ActivityArea.STAFF, "added a staff member"),
    STAFF_ACCESS_CHANGED(ActivityArea.STAFF, "changed a staff member's access"),
    STAFF_ENABLED(ActivityArea.STAFF, "enabled a staff member"),
    STAFF_DISABLED(ActivityArea.STAFF, "disabled a staff member"),
    STAFF_PASSWORD_SET(ActivityArea.STAFF, "set a staff member's password"),
    STAFF_REMOVED(ActivityArea.STAFF, "removed a staff member"),
    STAFF_PHOTO_REMOVED(ActivityArea.STAFF, "removed a staff member's photo"),
    // The owner's own roles (16 Nov 2026), logged in each of the owner's firms.
    STAFF_ROLE_ADDED(ActivityArea.STAFF, "made a staff role"),
    STAFF_ROLE_CHANGED(ActivityArea.STAFF, "changed a staff role"),
    STAFF_ROLE_REMOVED(ActivityArea.STAFF, "deleted a staff role"),

    // Sign-ins and own account
    SIGNED_IN(ActivityArea.SIGN_IN, "signed in"),
    SIGN_IN_FAILED(ActivityArea.SIGN_IN, "typed a wrong password"),
    PASSWORD_CHANGED(ActivityArea.SIGN_IN, "changed their password"),
    PASSWORD_SET_FROM_LINK(ActivityArea.SIGN_IN, "set their password from a link"),
    PROFILE_CHANGED(ActivityArea.SIGN_IN, "changed their profile"),
    PHOTO_CHANGED(ActivityArea.SIGN_IN, "changed their photo"),
    // Two-step sign-in (the Munim admin's account only, TwoStepService).
    TWO_STEP_TURNED_ON(ActivityArea.SIGN_IN, "set up two-step sign-in"),
    TWO_STEP_FAILED(ActivityArea.SIGN_IN, "typed a wrong sign-in code"),
    TWO_STEP_RECOVERY_USED(ActivityArea.SIGN_IN, "used a recovery code"),

    // Firms and accounts (sign-up)
    FIRM_ADDED(ActivityArea.SETTINGS, "added the firm"),
    SIGNED_UP(ActivityArea.SIGN_IN, "signed up");

    private final ActivityArea area;
    private final String label;

    ActivityAction(ActivityArea area, String label) {
        this.area = area;
        this.label = label;
    }

    public ActivityArea area() {
        return area;
    }

    public String label() {
        return label;
    }

    /** The action stored under {@code name}, or null for an unknown (older) one. */
    public static ActivityAction parse(String name) {
        if (name == null) return null;
        try {
            return valueOf(name);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
