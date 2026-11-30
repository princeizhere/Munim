package com.server.importing.rows;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * An invoice's header in its title lines (the text above the table, or what a vision read saw):
 * the supplier, the invoice number, the date and the total. Each is null when not found; nothing is
 * guessed from a line that doesn't say what it is, except a firm's name at the top before the
 * buyer's block ("GIRIRAJ SANITARY STORES" over "Buyer (Bill to)").
 */
final class Headers {

    private static final Pattern PARTY_LABEL = Pattern.compile(
            "(?i)^\\s*(?:m/s\\.?|messrs\\.?|supplier(?:'s)?(?:\\s+name)?|party(?:\\s+name)?|seller|sold\\s+by|vendor|from)\\s*[:\\-]?\\s+(.{2,80})$");
    private static final Pattern BUYER = Pattern.compile(
            "(?i)\\b(?:buyer|bill\\s*to|billed\\s+to|consignee|ship\\s*to|shipped\\s+to|customer|sold\\s+to|recipient|party\\s*details)\\b");
    private static final Pattern FIRM = Pattern.compile(
            "(?i)\\b(?:traders?|trading|enterprises?|agenc(?:y|ies)|sales|corporation|co\\.?|company|stores?|industries|distributors?"
                    + "|brothers|bros\\.?|sons|pvt\\.?|private|ltd\\.?|limited|llp|mart|suppliers?|wholesalers?|wholesale|hardware"
                    + "|sanitary|kirana|marketing|associates|impex|exports?|imports?|emporium|depot|centre|center|bhandar|udyog)\\b");
    private static final Pattern NOT_A_FIRM = Pattern.compile(
            "(?i)\\b(?:invoice|bill\\s+of\\s+supply|estimate|quotation|challan|cash\\s+memo|original|duplicate|triplicate|gstin|gst\\s*no"
                    + "|phone|mobile|ph\\.?|tel|email|e-mail|state\\s+name|code|pan|address|dated|date|page)\\b|@|www\\.");
    private static final Pattern NUMBER_LABEL = Pattern.compile(
            "(?i)\\b(?:invoice|inv|bill|voucher|vch|memo|challan)\\.?\\s*(?:no|number|num|#)\\.?\\s*[:#\\-.]?\\s*([A-Z0-9][A-Z0-9/\\-]{0,29})?",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern DATE_LABEL = Pattern.compile(
            "(?i)\\b(?:invoice\\s+date|bill\\s+date|dated|date|dt)\\b\\.?\\s*[:\\-]?\\s*(\\d{1,2}[-/. ][A-Za-z0-9]{1,9}[-/. ]\\d{2,4}|\\d{4}-\\d{1,2}-\\d{1,2})?");
    private static final Pattern TOTAL_LABEL = Pattern.compile(
            "(?i)^\\s*((?:grand|net|sub|bill|invoice)?\\s*-?\\s*total(?:\\s+amount)?|net\\s+amount|amount\\s+payable|कुल(?:\\s*योग)?|योग)\\b[^0-9₹(\\-]*(.*)$");

    private Headers() {
    }

    /** The supplier: a labelled line ("M/s ...", "Supplier: ..."), else the first firm-like line above the buyer's block. */
    static String party(List<String> titles) {
        for (String t : titles) {
            String line = RowValues.clean(t);
            if (line == null) continue;
            Matcher m = PARTY_LABEL.matcher(firstCell(line));
            if (m.matches()) {
                String p = RowValues.clean(firstCell(m.group(1)));
                if (p != null && p.matches("(?s).*\\p{L}.*")) return RowValues.fit(p, 150);
            }
        }
        for (String t : titles) {
            String line = RowValues.clean(firstCell(t));
            if (line == null) continue;
            if (BUYER.matcher(line).find()) break; // what follows is the buyer: the firm importing
            if (line.length() > 80 || NOT_A_FIRM.matcher(line).find()) continue;
            if (FIRM.matcher(line).find() && line.matches("(?s).*\\p{L}.*")) return RowValues.fit(line, 150);
        }
        // An invoice laid out as Tally prints it: the seller's name is the first line above the
        // buyer's block that isn't a label ("DDS" over "Buyer (Bill to)"), firm-like or not.
        String seller = null;
        for (String t : titles) {
            String line = RowValues.clean(cells(t)[0]);
            if (line == null) continue;
            if (BUYER.matcher(line).find()) return seller;
            if (seller == null && line.length() <= 80 && !NOT_A_FIRM.matcher(line).find() && line.matches("(?s).*\\p{L}{2}.*")
                    && !line.matches("(?s).*\\d{3,}.*")) {
                seller = RowValues.fit(line, 150);
            }
        }
        return null;
    }

    /**
     * The invoice number: after "Invoice No." in the same cell, or the cell under it (a title line's
     * cells are a tab or 2+ spaces apart: Tally prints "Invoice No." over "DDS/2289/2026-27").
     */
    static String number(List<String> titles) {
        for (int i = 0; i < titles.size(); i++) {
            String[] cells = cells(titles.get(i));
            for (int c = 0; c < cells.length; c++) {
                String cell = RowValues.clean(cells[c]);
                if (cell == null) continue;
                Matcher m = NUMBER_LABEL.matcher(cell);
                if (!m.find()) continue;
                String v = m.group(1);
                if (v != null && v.matches(".*\\d.*")) return v;
                if (i + 1 < titles.size()) {
                    String below = cell(titles.get(i + 1), c);
                    if (below != null && below.matches("[A-Za-z0-9/\\-]{1,30}") && below.matches(".*\\d.*")) return below;
                }
            }
        }
        return null;
    }

    /** The invoice date: after "Date"/"Dated" in the same cell, or the cell under it. */
    static LocalDate date(List<String> titles, LocalDate today) {
        for (int i = 0; i < titles.size(); i++) {
            String[] cells = cells(titles.get(i));
            for (int c = 0; c < cells.length; c++) {
                String cell = RowValues.clean(cells[c]);
                if (cell == null) continue;
                Matcher m = DATE_LABEL.matcher(cell);
                while (m.find()) {
                    LocalDate d = m.group(1) != null ? RowValues.date(m.group(1), today) : null;
                    if (d != null) return d;
                    if (m.group(1) == null && i + 1 < titles.size()) {
                        d = RowValues.date(cell(titles.get(i + 1), c), today);
                        if (d != null) return d;
                    }
                }
            }
        }
        return null;
    }

    /** A total in the titles: {kind ("grand" for grand/net/payable, else "total"), amount}; null when none. */
    static Object[] total(String line) {
        String s = RowValues.clean(line);
        if (s == null || s.length() > 120) return null;
        Matcher m = TOTAL_LABEL.matcher(s.replace('\t', ' '));
        if (!m.matches()) return null;
        BigDecimal v = lastAmount(m.group(2));
        if (v == null) return null;
        String label = m.group(1).toLowerCase(Locale.ROOT);
        boolean grand = label.contains("grand") || label.contains("net") || label.contains("payable");
        return new Object[]{grand ? "grand" : "total", v};
    }

    /** The last amount among a row's or line's cells ("Total | 120 | | 6,300.00" → 6300.00); null when none. */
    static BigDecimal lastAmount(String text) {
        if (text == null) return null;
        String[] parts = text.split("\\t|\\s{2,}|\\|");
        for (int i = parts.length - 1; i >= 0; i--) {
            RowValues.Amount a = RowValues.amount(parts[i]);
            if (a != null) return a.value();
        }
        RowValues.Amount a = RowValues.amount(text);
        return a == null ? null : a.value();
    }

    /** The text before the first column gap (a tab, or 2+ spaces). */
    private static String firstCell(String line) {
        String[] parts = line.split("\\t|\\s{3,}");
        return parts.length == 0 ? line : parts[0];
    }

    /** A title line's cells: a tab or 2+ spaces apart. */
    private static String[] cells(String line) {
        String[] parts = line.split("\\t|\\s{2,}");
        return parts.length == 0 ? new String[]{line} : parts;
    }

    private static String cell(String line, int col) {
        if (line == null) return null;
        String[] parts = cells(line);
        return col < parts.length ? RowValues.clean(parts[col]) : RowValues.clean(parts[0]);
    }
}
