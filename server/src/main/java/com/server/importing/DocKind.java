package com.server.importing;

/**
 * What a document looks like, whatever page it was imported on: Stage 2 or 4 decides it for parsed
 * files, the vision schemas return it as {@code doc_kind}. An {@code INVOICE} on the Purchases import
 * becomes a purchase (owner, 3 Nov 2026), see {@link ReadResult#suggestedTarget()}.
 */
public enum DocKind {
    /** A purchase or sale bill: lines with qty, rate and amount, often a party and a total. */
    INVOICE,
    /** Items with prices. */
    PRICE_LIST,
    /** Items with quantities (a stock summary). */
    STOCK_LIST,
    /** Customers or suppliers, with or without balances. */
    PARTY_LIST,
    /** A dues register (khata, udhaar bahi): names and amounts owed. */
    REGISTER,
    /** None of these, or not known. */
    OTHER
}
