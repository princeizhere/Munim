package com.server.importing;

/**
 * One thing a column (or a photo's line) can hold for an {@link ImportTarget}: "name", "qty", "mobile".
 * The {@code key} is what the API, the AI read's prompts, the client's review table and
 * {@link ImportRow#values()} use; it is unique within a target, not across targets ("name" is in
 * all of them).
 *
 * @param key      the wire name, snake_case ("sale_price")
 * @param label    the review table's English heading ("Sale price")
 * @param required a row without it is {@link ImportRow.Status#UNREAD}; a mapping without it can't import
 * @param test     how a cell's value is checked (Stage 3's value score, Stage 4's reading)
 * @param role     where it comes from and whether it is saved
 */
public record TargetField(String key, String label, boolean required, Test test, Role role) {

    /** The value test a column's cells are scored with (Stage 3) and read with (Stage 4). */
    public enum Test {
        /** Any text. */
        TEXT,
        /** A record's name: letters, at least 80% of the column distinct. */
        NAME,
        /** An Indian mobile ({@code ImportValues.mobile}). */
        MOBILE,
        /** A GSTIN: 15 characters with its checksum. */
        GSTIN,
        /** A PIN code: 6 digits, the first 1-9. */
        PIN,
        /** Rupees: Indian grouping, ₹/Rs, Dr/Cr suffix allowed ({@code ImportValues.amount}). */
        MONEY,
        /** A quantity, with or without a unit after it ("60 PC"). */
        QTY,
        /** A unit name or code (PC, KG, BOX, Nos). */
        UNIT,
        /** A date: dd/mm/yy, dd-MMM-yyyy, an Excel serial. */
        DATE,
        /** Dr or Cr, in its own column. */
        DR_CR,
        /** A percentage. */
        PERCENT,
        /** An HSN/SAC code: 4, 6 or 8 digits. */
        HSN,
        /** A serial number: 1..n. */
        SERIAL,
        /** A barcode: digits (EAN/UPC) or a short code. */
        BARCODE,
        /** Yes/no: a paid marker (✓, paid, जमा). */
        FLAG
    }

    /** Where a field's value comes from, and whether it is saved. */
    public enum Role {
        /** A column of the table (or a photo line's value); saved. */
        COLUMN,
        /**
         * The document's header, found in its titles or text rather than in a column (a purchase
         * invoice's supplier, number, date and total): see {@link DocumentHeader}. A column may still
         * be mapped to it (a register with a Date column).
         */
        HEADER,
        /**
         * Recognised so it isn't taken for something else, then never saved: MRP on a purchase's or a
         * sale's lines (owner, 3 Nov 2026: never used as cost; the Products import keeps it as the
         * product's MRP since 6 Nov 2026), HSN, a serial number, a tax rate. A column mapped to it
         * is shown as "ignored" with the reason.
         */
        IGNORED
    }

    static TargetField column(String key, String label, Test test) {
        return new TargetField(key, label, false, test, Role.COLUMN);
    }

    static TargetField required(String key, String label, Test test) {
        return new TargetField(key, label, true, test, Role.COLUMN);
    }

    static TargetField header(String key, String label, Test test) {
        return new TargetField(key, label, false, test, Role.HEADER);
    }

    static TargetField ignored(String key, String label, Test test) {
        return new TargetField(key, label, false, test, Role.IGNORED);
    }
}
