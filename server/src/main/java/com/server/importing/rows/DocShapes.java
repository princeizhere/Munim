package com.server.importing.rows;

import com.server.importing.ColumnMapping;
import com.server.importing.DocKind;
import com.server.importing.ImportRow;
import com.server.importing.ImportTarget;
import com.server.importing.InterpretedRows;
import com.server.importing.RawTable;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * What a parsed table looks like, for the preview's {@code docKind} and {@code suggestedTarget}
 * (plan §7 decision 1, owner 3 Nov 2026): a file whose lines check out as qty × rate (less a
 * discount) = amount, with a supplier in its titles, is an invoice, and on any import but the lines
 * ones it is suggested as PURCHASE_LINES (opened in the Update Inventory review, saved as a purchase).
 * <p>
 * Works whatever the target's mapping holds: on the Products import an invoice's Amount and Disc
 * columns are usually left unmapped, so the amount and discount are looked for among each row's
 * cells. Called by the orchestrator after {@link com.server.importing.RowInterpreter#rows}; reads
 * nothing but what it's given.
 */
public final class DocShapes {

    /** At least this share of the lines with a qty and a rate must check out. */
    private static final double INVOICE_SHARE = 0.8;
    private static final BigDecimal HUNDRED = new BigDecimal("100");

    private DocShapes() {
    }

    /**
     * What the table is, and the target it should rather be imported as (null when it fits).
     *
     * @param docKind         INVOICE, PRICE_LIST, STOCK_LIST, PARTY_LIST, REGISTER or OTHER
     * @param suggestedTarget PURCHASE_LINES for an invoice with a supplier on another import; else null
     * @param supplier        the supplier found in the titles (null when none)
     */
    public record Shape(DocKind docKind, ImportTarget suggestedTarget, String supplier) {
    }

    /** The shape of {@code table} as read with {@code mapping} into {@code rows}. */
    public static Shape of(RawTable table, ColumnMapping mapping, InterpretedRows rows) {
        ImportTarget target = mapping.target();
        List<String> titles = new ArrayList<>(mapping.titles());
        for (String t : table.titles()) if (!titles.contains(t)) titles.add(t);
        String supplier = Headers.party(titles);
        if (supplier == null && rows.header() != null) supplier = rows.header().party();

        int priced = 0, checked = 0;
        boolean anyQty = false, anyPrice = false;
        for (ImportRow r : rows.rows()) {
            if (r.status() != ImportRow.Status.OK && r.status() != ImportRow.Status.CHECK) continue;
            BigDecimal qty = r.values().get("qty") instanceof BigDecimal q ? q : null;
            BigDecimal rate = rate(r.values());
            if (qty != null) anyQty = true;
            if (rate != null) anyPrice = true;
            if (qty == null || rate == null || qty.signum() <= 0) continue;
            priced++;
            if (checksOut(qty, rate, r)) checked++;
        }
        boolean invoice = priced > 0 && checked >= Math.max(1, Math.ceil(priced * INVOICE_SHARE)) && (priced >= 2 || supplier != null);
        DocKind kind = switch (target) {
            case CUSTOMERS, SUPPLIERS -> DocKind.PARTY_LIST;
            case DUES -> DocKind.REGISTER;
            case PURCHASE_LINES, SALE_LINES -> DocKind.INVOICE;
            case PRODUCTS -> invoice ? DocKind.INVOICE : anyQty ? DocKind.STOCK_LIST : anyPrice ? DocKind.PRICE_LIST : DocKind.OTHER;
        };
        boolean lines = target == ImportTarget.PURCHASE_LINES || target == ImportTarget.SALE_LINES;
        ImportTarget suggested = invoice && supplier != null && !lines ? ImportTarget.PURCHASE_LINES : null;
        return new Shape(kind, suggested, supplier);
    }

    /** The line's rate: a lines target's, else the first price a Products mapping read. */
    private static BigDecimal rate(Map<String, Object> v) {
        for (String k : List.of("rate", "unit_price", "cost_price", "sale_price", "wholesale_price")) {
            if (v.get(k) instanceof BigDecimal b && b.signum() > 0) return b;
        }
        return null;
    }

    /**
     * Whether qty × rate, less a discount, is an amount on the row: its own amount when read, else
     * any amount among its cells, with the discount read or any percentage among its cells.
     */
    private static boolean checksOut(BigDecimal qty, BigDecimal rate, ImportRow r) {
        List<BigDecimal> discounts = new ArrayList<>();
        discounts.add(BigDecimal.ZERO);
        if (r.values().get("discount_percent") instanceof BigDecimal d) discounts.add(d);
        List<BigDecimal> amounts = new ArrayList<>();
        if (r.values().get("amount") instanceof BigDecimal a) amounts.add(a);
        List<BigDecimal> cells = new ArrayList<>();
        for (String cell : r.raw()) {
            String c = RowValues.clean(cell);
            if (c == null) continue;
            if (c.contains("%")) {
                BigDecimal p = RowValues.percent(c);
                if (p != null) discounts.add(p);
                continue;
            }
            if (amounts.size() < 12) {
                RowValues.Amount a = RowValues.amount(c);
                if (a != null && a.value().signum() > 0) amounts.add(a.value());
            }
            RowValues.Amount v = RowValues.amount(c);
            if (v != null) cells.add(v.value());
        }
        BigDecimal gross = qty.multiply(rate);
        for (BigDecimal d : discounts) {
            BigDecimal expected = gross.multiply(HUNDRED.subtract(d)).divide(HUNDRED, 4, RoundingMode.HALF_UP);
            for (BigDecimal a : amounts) {
                // The rate itself or the qty itself isn't the amount: at qty 1 it is one only when
                // another cell holds it too (the rate's own cell proves nothing).
                if (a.compareTo(rate) == 0 || a.compareTo(qty) == 0) {
                    if (qty.compareTo(BigDecimal.ONE) != 0) continue;
                    if (cells.stream().filter(x -> x.compareTo(a) == 0).count() < 2) continue;
                }
                if (TableRows.near(expected, a)) return true;
            }
        }
        return false;
    }
}
