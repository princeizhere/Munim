package com.server.model;

/** What part of the business an activity entry is about: the Activity page's "Type" filter. */
public enum ActivityArea {
    BILLS("Bills"),
    PAYMENTS("Payments"),
    PURCHASES("Purchases"),
    STOCK("Stock"),
    PRODUCTS("Products"),
    CUSTOMERS("Customers"),
    SUPPLIERS("Suppliers"),
    SETTINGS("Settings"),
    STAFF("Staff"),
    SIGN_IN("Sign-ins"),
    ADMIN("Munim team");

    private final String label;

    ActivityArea(String label) {
        this.label = label;
    }

    public String label() {
        return label;
    }
}
