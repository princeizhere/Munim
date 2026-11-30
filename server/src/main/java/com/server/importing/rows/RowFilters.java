package com.server.importing.rows;

import java.text.Normalizer;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * The rows every reader leaves out (plan §4 Stage 4), one place for all of them: what was
 * {@code SpreadsheetImportReader.TOTAL} and {@code PdfParserService.CHARGE}/{@code SKIP_LINE}.
 * <ul>
 *   <li>totals: Total, Sub Total, Grand Total, Net Total, Net Amount, कुल, योग (and, in Stage 4, a row of
 *       numbers only under a blank name that is the sum of the rows above: Tally's unlabelled sum);</li>
 *   <li>charges: Round Off, Freight, Cartage/Carting, Hamali, Packing, Loading, Forwarding,
 *       Transport;</li>
 *   <li>taxes and discounts: CGST, SGST, IGST, GST, Tax, VAT, Cess, Less Discount;</li>
 *   <li>carried over: c/f, b/f, Carried Forward, Brought Forward;</li>
 *   <li>a heading row repeated on a new page; blank rows.</li>
 * </ul>
 * The whole cell must be the word (numbers, rates and punctuation around it aside): "PACKING TAPE"
 * and "Total Care Toothpaste" are products, "Packing Charges", "CGST @ 9%" and "Total :" are not.
 */
public final class RowFilters {

    /** Why a row is left out: what the preview's note says. */
    public enum Kind {
        TOTAL("a total row"),
        ROUND_OFF("a round-off row"),
        CHARGE("a charge row (freight, cartage, hamali, packing, loading)"),
        TAX("a tax row (CGST, SGST, IGST)"),
        DISCOUNT("a discount row"),
        CARRIED("a carried-over row (c/f, b/f)"),
        HEADING("the headings again");

        private final String note;

        Kind(String note) {
            this.note = note;
        }

        /** "Left out: a total row." */
        public String note() {
            return "Left out: " + note + ".";
        }
    }

    private static final String LEAD = "(?:(?:less|add|by|to|output|input|ded|deduct)\\s*:?\\s*)?";
    private static final String TAIL = "(?:\\s+(?:charges?|chgs?|exp|expenses?|amount|amt|value|rs|inr|a/c|ac|account|payable|due))*";

    private static final Pattern TOTAL = Pattern.compile("^" + LEAD
            + "(?:(?:grand|sub|net|page|bill|invoice|final)\\s*-?\\s*total(?:\\s+(?:qty|quantity|items?|amount|amt|value|payable|due|outstanding|balance))*"
            + "|total(?:\\s+(?:qty|quantity|items?|amount|amt|value|payable|due|outstanding|balance|rs|inr))*"
            + "|net\\s+(?:amount|amt|payable|value)|amount\\s+payable|bill\\s+amount\\s+total"
            + "|कुल(?:\\s*(?:योग|जोड़?|रकम|राशि|बकाया|बाकी))?|योग|जोड़?|टोटल)$");
    private static final Pattern ROUND_OFF = Pattern.compile("^" + LEAD + "(?:round(?:ed|ing)?\\s*-?\\s*off|r\\s*/\\s*off|roundoff)" + TAIL + "$");
    private static final Pattern CHARGE = Pattern.compile("^" + LEAD
            + "(?:freight|cartage|carting|cartge|hamali|hammali|packing(?:\\s*(?:&|and)\\s*forwarding)?|forwarding"
            + "|loading(?:\\s*(?:&|and)\\s*unloading)?|unloading|transport(?:ation)?|delivery\\s+charges?|courier\\s+charges?"
            + "|भाड़ा|भाडा|हमाली|पैकिंग)" + TAIL + "$");
    private static final Pattern TAX = Pattern.compile("^" + LEAD
            + "(?:(?:c|s|i|ut)\\s*gst|gst|vat|cess|tcs|tds|tax(?:es)?|total\\s+tax|tax\\s+amount|gst\\s+amount)" + TAIL + "$");
    private static final Pattern DISCOUNT = Pattern.compile("^" + LEAD
            + "(?:(?:cash|trade|special|spl|scheme|bill|extra)\\s+)?(?:discount|disc)" + TAIL + "$");
    private static final Pattern CARRIED = Pattern.compile("^(?:balance\\s+)?"
            + "(?:c\\s*/\\s*f|b\\s*/\\s*f|c\\s*/\\s*d|b\\s*/\\s*d|c\\s*/\\s*o|b\\s*/\\s*o"
            + "|carried\\s+(?:forward|over|fwd)|brought\\s+(?:forward|over|fwd))$");

    private RowFilters() {
    }

    /**
     * What a row is that is left out, from its cells, or null when it's a data row (or blank: see
     * {@link #blank}). {@code nameColumn} is the column read as the name (-1 when none): a total or
     * charge word there counts; elsewhere it counts only when the name cell is blank ("" | "" |
     * "Total" | "6,300.00"). {@code headings} are the columns' headings (null or "" where none):
     * a row repeating them is {@link Kind#HEADING}.
     */
    public static Kind skip(List<String> cells, int nameColumn, List<String> headings) {
        if (cells == null || blank(cells)) return null;
        String name = nameColumn >= 0 && nameColumn < cells.size() ? cells.get(nameColumn) : null;
        boolean nameBlank = RowValues.clean(name) == null;
        if (!nameBlank) {
            Kind k = kindOf(name);
            if (k != null) return k;
        } else {
            for (String c : cells) {
                Kind k = kindOf(c);
                if (k != null) return k;
            }
        }
        return repeatsHeadings(cells, headings) ? Kind.HEADING : null;
    }

    /**
     * Whether every non-blank cell is an amount or a percentage ("36,517.28"; "357 PC" is not: it has
     * a unit). With a blank name and a number that is its column's sum above, it is a total with no
     * label (Tally prints the lines' sum so, above the taxes): see TableRows.
     */
    static boolean numbersOnly(List<String> cells) {
        boolean any = false;
        for (String c : cells) {
            String s = RowValues.clean(c);
            if (s == null) continue;
            if (RowValues.amount(s) == null && RowValues.percent(s) == null) return false;
            any = true;
        }
        return any;
    }

    /** What one cell's text is (a total, a charge...), or null for anything else. */
    public static Kind kindOf(String cell) {
        String t = words(cell);
        if (t == null) return null;
        if (TOTAL.matcher(t).matches()) return Kind.TOTAL;
        if (ROUND_OFF.matcher(t).matches()) return Kind.ROUND_OFF;
        if (TAX.matcher(t).matches()) return Kind.TAX;
        if (DISCOUNT.matcher(t).matches()) return Kind.DISCOUNT;
        if (CHARGE.matcher(t).matches()) return Kind.CHARGE;
        if (CARRIED.matcher(t).matches()) return Kind.CARRIED;
        return null;
    }

    /** Whether every cell is blank (spaces, dashes or dots only count as blank). */
    public static boolean blank(List<String> cells) {
        if (cells == null) return true;
        for (String c : cells) {
            String s = RowValues.clean(c);
            if (s != null && !s.matches("[-–—.·_=*]+")) return false;
        }
        return true;
    }

    /**
     * Whether the row is the heading row again (a report that repeats it on each page): at least
     * two of its non-blank cells (or its only one) are their column's heading, or a part of a
     * two-row heading ("Qty" under "Opening Qty"), and at least 60% of them are.
     */
    static boolean repeatsHeadings(List<String> cells, List<String> headings) {
        if (headings == null || headings.isEmpty()) return false;
        int nonBlank = 0, same = 0;
        for (int i = 0; i < cells.size(); i++) {
            String c = headingKey(cells.get(i));
            if (c.isEmpty()) continue;
            nonBlank++;
            String h = i < headings.size() ? headingKey(headings.get(i)) : "";
            if (h.isEmpty()) continue;
            if (h.equals(c) || (" " + h + " ").contains(" " + c + " ")) same++;
        }
        if (nonBlank == 0) return false;
        return (same >= 2 || (same == 1 && nonBlank == 1)) && same * 10 >= nonBlank * 6;
    }

    /** A heading compared: letters and digits of any script, lower case, single spaces. */
    static String headingKey(String raw) {
        String s = RowValues.clean(raw);
        if (s == null || s.length() > 80) return "";
        return Normalizer.normalize(s, Normalizer.Form.NFC).toLowerCase(Locale.ROOT)
                .replaceAll("[^\\p{L}\\p{M}\\p{N}]+", " ").trim();
    }

    /**
     * A cell's words as matched: lower case, NFC; numbers, %, @, ₹, Rs, brackets and punctuation
     * dropped ("CGST @ 9% :" → "cgst", "Round Off (-)" → "round off"); "/" and "&" kept (c/f,
     * packing & forwarding). Null for a cell with no letters or one too long to be a label.
     */
    static String words(String raw) {
        String s = RowValues.clean(raw);
        if (s == null || s.length() > 60) return null;
        s = Normalizer.normalize(s, Normalizer.Form.NFC).toLowerCase(Locale.ROOT);
        s = s.replace('ड़', 'ड'); // ड़ written as one character: compared without its dot
        s = s.replace("़", "");
        s = s.replaceAll("₹|\\brs\\b\\.?|\\binr\\b", " ");
        s = s.replaceAll("[^\\p{L}\\p{M}/&\\s]", " ");
        s = s.replaceAll("\\s*/\\s*", "/").replaceAll("\\s+", " ").trim();
        // A stray slash left by the numbers removed ("@ 9 / -"): only "c/f"-like words keep one.
        s = s.replaceAll("(^|\\s)/|/(\\s|$)", " ").replaceAll("\\s+", " ").trim();
        if (s.isEmpty() || !s.matches(".*\\p{L}.*")) return null;
        return s;
    }
}
