package com.server.importing;

import com.server.importing.TargetField.Test;

import java.util.List;
import java.util.Optional;

import static com.server.importing.TargetField.column;
import static com.server.importing.TargetField.header;
import static com.server.importing.TargetField.ignored;
import static com.server.importing.TargetField.required;

/**
 * What a file is being imported into, and the fields each target reads (universal import, plan §4).
 * Stored by name in {@code import_uploads} and {@code ai_reads} (varchar(20)).
 */
public enum ImportTarget {

    /** The Products page's import: the catalogue, with opening stock. */
    PRODUCTS(List.of(
            required("name", "Item name", Test.NAME),
            column("category", "Category", Test.TEXT),
            column("company", "Company", Test.TEXT),
            column("unit", "Unit", Test.UNIT),
            column("qty", "Opening qty", Test.QTY),
            column("mrp", "MRP", Test.MONEY),
            column("sale_price", "Sale price", Test.MONEY),
            column("cost_price", "Cost price", Test.MONEY),
            column("godown", "Godown", Test.TEXT),
            ignored("hsn", "HSN (ignored)", Test.HSN),
            ignored("serial", "S.No (ignored)", Test.SERIAL))),

    /** The Customers page's import. A balance is ignored unless "Also add balances as opening dues" is ticked (then DUES). */
    CUSTOMERS(parties()),

    /** The Suppliers page's import: a balance becomes what the firm owes the supplier. */
    SUPPLIERS(parties()),

    /**
     * The lines of a purchase invoice (Purchases import, Update Inventory). Saved as a purchase
     * (stock plus the supplier's due) through the Update Inventory review (owner, 3 Nov 2026).
     */
    PURCHASE_LINES(List.of(
            required("name", "Item name", Test.NAME),
            column("qty", "Qty", Test.QTY),
            column("unit", "Unit", Test.UNIT),
            column("rate", "Rate", Test.MONEY),
            column("discount_percent", "Disc %", Test.PERCENT),
            column("amount", "Amount", Test.MONEY),
            column("mrp", "MRP", Test.MONEY),
            // The pieces in one billed unit as the bill says them ("Bag 1, Qty 600": 600; "X 180 CAKES": 180).
            column("pieces_per_unit", "Pieces in 1", Test.QTY),
            // Loose pieces bought on a line besides its cases ("2 CS + 5 EA": 5; owner, 22 Nov 2026).
            column("loose_pieces", "Loose pieces", Test.QTY),
            header("supplier", "Supplier", Test.NAME),
            header("invoice_number", "Invoice no.", Test.TEXT),
            header("date", "Date", Test.DATE),
            header("total", "Total", Test.MONEY),
            ignored("hsn", "HSN (ignored)", Test.HSN),
            ignored("serial", "S.No (ignored)", Test.SERIAL),
            ignored("tax_percent", "GST % (ignored)", Test.PERCENT))),

    /** The lines of a sale bill (Bills, Add Bill from a photo or file). */
    SALE_LINES(List.of(
            required("name", "Item name", Test.NAME),
            column("qty", "Qty", Test.QTY),
            column("unit", "Unit", Test.UNIT),
            column("unit_price", "Unit price", Test.MONEY),
            column("amount", "Amount", Test.MONEY),
            ignored("mrp", "MRP (ignored)", Test.MONEY),
            ignored("hsn", "HSN (ignored)", Test.HSN),
            ignored("serial", "S.No (ignored)", Test.SERIAL))),

    /** Customers' opening dues (Import Dues, or a customer list's balances when the owner ticks the box). */
    DUES(List.of(
            required("customer_name", "Customer", Test.NAME),
            column("mobile", "Mobile", Test.MOBILE),
            column("reference", "Bill no.", Test.TEXT),
            column("date", "Date", Test.DATE),
            required("amount", "Amount due", Test.MONEY),
            column("paid", "Paid", Test.FLAG)));

    private final List<TargetField> fields;

    ImportTarget(List<TargetField> fields) {
        this.fields = fields;
    }

    /** Customers and suppliers read the same fields. */
    private static List<TargetField> parties() {
        return List.of(
                required("name", "Name", Test.NAME),
                column("mobile", "Mobile", Test.MOBILE),
                column("city", "City", Test.TEXT),
                column("address", "Address", Test.TEXT),
                column("address2", "Address line 2", Test.TEXT),
                column("state", "State", Test.TEXT),
                column("pin", "PIN", Test.PIN),
                column("gstin", "GSTIN", Test.GSTIN),
                column("group", "Group", Test.TEXT),
                column("balance", "Balance", Test.MONEY),
                column("dr_cr", "Dr/Cr", Test.DR_CR),
                column("debit", "Debit", Test.MONEY),
                column("credit", "Credit", Test.MONEY),
                ignored("serial", "S.No (ignored)", Test.SERIAL));
    }

    /** Every field, in chip order. */
    public List<TargetField> fields() {
        return fields;
    }

    /** The field with this key, if the target has it. */
    public Optional<TargetField> field(String key) {
        return fields.stream().filter(f -> f.key().equals(key)).findFirst();
    }

    /** The fields a row and a mapping can't do without. */
    public List<TargetField> requiredFields() {
        return fields.stream().filter(TargetField::required).toList();
    }
}
