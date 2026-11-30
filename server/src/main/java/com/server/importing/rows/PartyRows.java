package com.server.importing.rows;

import com.server.importing.ImportRow;
import com.server.importing.ImportTarget;
import com.server.importing.InterpretedRows;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * The Customers and Suppliers imports' rows: name, mobile, city, address, state, PIN, GSTIN, group
 * and balance.
 * <ul>
 *   <li>the balance is read as {@code SpreadsheetImportReader.balance} reads it: Dr/Cr in the cell
 *       or a column of its own, or Debit and Credit columns; a plain number the account's usual way
 *       round. It is kept as what the customer owes (or the firm owes the supplier), ≥ 0: an advance
 *       starts at 0, with a note. Debit, credit and Dr/Cr are folded into {@code balance}, not kept;</li>
 *   <li>a group heading row ("Sundry Debtors") is left out and its group filled down; an account in a
 *       group that isn't customers or suppliers (Bank Accounts, Duties &amp; Taxes) is left out; one in
 *       the other list's group (a creditor on the Customers import) is CHECK. A group read by the AI
 *       (a photo, PDF or text file) never leaves a row out: a group that isn't customers or suppliers
 *       is CHECK there, and it isn't part of the same-account key;</li>
 *   <li>the same account twice (a bill-wise list) is one row: the balances are added there and the
 *       later rows left out, unless their mobiles differ (CHECK: two people of one name);</li>
 *   <li>a mobile, PIN or GSTIN that isn't one is left out (CHECK); a balance that can't be read is UNREAD.</li>
 * </ul>
 */
@Component
public class PartyRows extends TableRows {

    private enum Kind { CUSTOMER, SUPPLIER, OTHER, ANY }

    /** Tally's and Busy's groups that hold no customers or suppliers. */
    private static final Pattern NOT_PARTIES = Pattern.compile("(?i)\\b(?:bank|cash|capital|expenses?|incomes?|revenue|duties|taxes"
            + "|fixed\\s+assets?|investments?|loans?|provisions?|reserves?|surplus|purchase\\s+accounts?|sales?\\s+accounts?"
            + "|stock[- ]in[- ]hand|suspense|deposits?|salary|salaries|branch|divisions?)\\b");

    @Override
    public Set<ImportTarget> targets() {
        return EnumSet.of(ImportTarget.CUSTOMERS, ImportTarget.SUPPLIERS);
    }

    /** The group a heading row named, filled down to the rows under it (per table, so per {@link #rows} call). */
    private final ThreadLocal<String> groupAbove = new ThreadLocal<>();

    @Override
    public InterpretedRows rows(com.server.importing.RawTable table, com.server.importing.ColumnMapping mapping) {
        groupAbove.remove();
        try {
            return super.rows(table, mapping);
        } finally {
            groupAbove.remove();
        }
    }

    @Override
    void read(Context ctx, int row, Map<String, String> texts, String lineText, Read read) {
        String rawName = texts.get("name");
        if (texts.size() == 1 && rawName != null && ctx.columns.size() > 1 && !ctx.fixing && !ctx.vision) {
            Kind k = kindOf(rawName);
            if (k == Kind.CUSTOMER || k == Kind.SUPPLIER || k == Kind.OTHER) {
                // A group heading in a grouped list ("Sundry Debtors"): its accounts follow.
                groupAbove.set(RowValues.fit(RowValues.clean(rawName), 100));
                read.skip = true;
                read.note("Left out: a group heading.");
                return;
            }
        }
        unglue(texts, read);
        String name = name(texts.get("name"), 150, ctx, read);
        if (name != null) read.values.put("name", name);

        String group = text(texts.get("group"), 100);
        String inGroup = group != null ? group : ctx.fixing ? null : groupAbove.get();
        if (inGroup != null) read.values.put("group", inGroup);
        Kind kind = inGroup == null ? Kind.ANY : kindOf(inGroup);
        Kind wanted = ctx.target == ImportTarget.SUPPLIERS ? Kind.SUPPLIER : Kind.CUSTOMER;
        if (kind == Kind.OTHER && !ctx.fixing) {
            String not = "its group '" + inGroup + "' isn't " + (wanted == Kind.SUPPLIER ? "suppliers" : "customers");
            if (ctx.vision) {
                // An AI-read group only flags the row: a group read wrong must never leave a party out.
                read.check("Check it belongs here: " + not + ".");
            } else {
                read.skip = true;
                read.note("Left out: " + not + ".");
                return;
            }
        }
        if ((kind == Kind.CUSTOMER || kind == Kind.SUPPLIER) && kind != wanted) {
            read.check("Its group '" + inGroup + "' is " + (kind == Kind.SUPPLIER ? "suppliers" : "customers") + ": check it belongs here.");
        }

        String mobileText = texts.get("mobile");
        if (mobileText != null) {
            String mobile = RowValues.mobile(mobileText);
            if (mobile == null) read.check("'" + RowValues.fit(mobileText, 30) + "' isn't a 10-digit mobile number, so it's left out.");
            else {
                read.values.put("mobile", mobile);
                if (RowValues.severalMobiles(mobileText)) read.note("Only the first mobile number is kept.");
            }
        }
        put(read, "city", text(texts.get("city"), 100));
        String a1 = text(texts.get("address"), 500), a2 = text(texts.get("address2"), 500);
        put(read, "address", a1 != null && a2 != null ? a1 + ", " + a2 : a1 != null ? a1 : a2);
        put(read, "state", text(texts.get("state"), 100));
        String pinText = texts.get("pin");
        if (pinText != null) {
            String pin = RowValues.pin(pinText);
            if (pin == null) read.check("'" + RowValues.fit(pinText, 20) + "' isn't a PIN code, so it's left out.");
            put(read, "pin", pin);
        }
        String gstText = texts.get("gstin");
        if (gstText != null) {
            String gstin = RowValues.gstin(gstText);
            if (gstin == null) read.check("'" + RowValues.fit(gstText, 30) + "' isn't a valid GSTIN, so it's left out.");
            put(read, "gstin", gstin);
        }
        balance(texts, wanted, read);
    }

    /** A balance at the end of a glued cell: "12,450.00", "12,450.00 Dr", "(1,500.00)", "8,760 Cr". */
    private static final Pattern TRAILING_BALANCE = Pattern.compile(
            "\\s+(\\(?-?\\d[\\d,]*\\.\\d{2}\\)?(?:\\s*(?:dr|cr)\\.?)?|-?\\d[\\d,]*(?:\\.\\d+)?\\s*(?:dr|cr)\\.?)$",
            Pattern.CASE_INSENSITIVE);
    /** A mobile inside a glued cell: "9876500000", "98765 00000", "+91 98765-00000", "098765 00000". */
    private static final Pattern MOBILE_IN_TEXT = Pattern.compile(
            "(?<![\\d\\w])(?:\\+?91[\\s-]?|0)?[6-9]\\d{4}[\\s-]?\\d{5}(?![\\d\\w])");
    /** A GSTIN inside a glued cell. */
    private static final Pattern GSTIN_IN_TEXT = Pattern.compile("(?<![A-Z0-9])\\d{2}[A-Z]{5}\\d{4}[A-Z][1-9A-Z]Z[0-9A-Z](?![A-Z0-9])",
            Pattern.CASE_INSENSITIVE);
    /** A serial in front of the name with no mark after it ("1 Ganesh Traders"): taken off only from a glued cell. */
    private static final Pattern BARE_SERIAL = Pattern.compile("^\\d{1,4}\\s+(?=\\p{L})");
    /** What may follow a mobile in a glued cell and be its city: one to three words of letters. */
    private static final Pattern CITY = Pattern.compile("^\\p{L}[\\p{L}\\p{M}.]*(?:\\s+\\p{L}[\\p{L}\\p{M}.]*){0,2}$");

    /**
     * A row whose columns were glued into its name cell (a PDF line read without column gaps:
     * "1 Ganesh Traders 9876500000 Indore 12,450.00 Dr"): the values that can be told apart are
     * taken out of it, each only into a field the row doesn't already have, and only when it can't be
     * part of a name:
     * <ul>
     *   <li>a balance at the end, written as money (two decimals, or Dr/Cr after it);</li>
     *   <li>a valid GSTIN anywhere (its check character must be right);</li>
     *   <li>a 10-digit mobile, the last one in the cell; what follows it is its city when it's one to
     *       three words of letters, else the mobile is left in (it can't be told what that text is);</li>
     *   <li>then, once anything was taken out (so the cell was surely glued), a bare serial in front
     *       ("1 Ganesh Traders"): "7 Star Traders" on its own keeps its 7.</li>
     * </ul>
     * Safe when the reader already split the row: a name without these is left as it is.
     */
    static void unglue(Map<String, String> texts, Read read) {
        String s = texts.get("name");
        if (s == null || !s.matches("(?s).*\\d.*") || s.length() > 300) return;
        String rest = s;
        Map<String, String> found = new LinkedHashMap<>();
        if (!texts.containsKey("balance") && !texts.containsKey("debit") && !texts.containsKey("credit")) {
            java.util.regex.Matcher m = TRAILING_BALANCE.matcher(rest);
            if (m.find() && m.start() > 0 && RowValues.amount(m.group(1)) != null) {
                found.put("balance", m.group(1).trim());
                rest = rest.substring(0, m.start()).trim();
            }
        }
        if (!texts.containsKey("gstin")) {
            java.util.regex.Matcher g = GSTIN_IN_TEXT.matcher(rest);
            if (g.find() && g.start() > 0 && RowValues.gstin(g.group()) != null) {
                found.put("gstin", g.group());
                rest = (rest.substring(0, g.start()) + " " + rest.substring(g.end())).replaceAll("\\s+", " ").trim();
            }
        }
        if (!texts.containsKey("mobile")) {
            java.util.regex.Matcher m = MOBILE_IN_TEXT.matcher(rest);
            int start = -1, end = -1;
            while (m.find()) {
                if (RowValues.mobile(m.group()) != null) {
                    start = m.start();
                    end = m.end();
                }
            }
            if (start > 0) {
                String after = rest.substring(end).trim();
                boolean cityAfter = !after.isEmpty() && CITY.matcher(after).matches() && !texts.containsKey("city");
                if (after.isEmpty() || cityAfter) {
                    found.put("mobile", rest.substring(start, end).trim());
                    if (cityAfter) found.put("city", after);
                    rest = rest.substring(0, start).trim();
                }
            }
        }
        if (found.isEmpty()) return;
        rest = BARE_SERIAL.matcher(rest).replaceFirst("");
        rest = rest.replaceAll("[\\s,;:|\\-]+$", "").trim();
        if (rest.isEmpty() || !rest.matches("(?s).*\\p{L}.*")) return; // nothing like a name left: the cell stays as it was
        texts.putAll(found);
        texts.put("name", rest);
        read.note("The name cell held more than the name: its " + String.join(", ", found.keySet()) + " taken out of it.");
    }

    /**
     * What the customer owes (or the firm owes the supplier), ≥ 0; an advance is 0 with a note.
     * From a balance with Dr/Cr (in the cell or its own column), or Debit and Credit columns; a plain
     * number is the account's usual way round.
     */
    private static void balance(Map<String, String> texts, Kind wanted, Read read) {
        String balText = texts.get("balance"), drCrText = texts.get("dr_cr");
        String debitText = texts.get("debit"), creditText = texts.get("credit");
        BigDecimal owed;
        if (balText != null) {
            RowValues.Amount a = RowValues.amount(balText);
            if (a == null) {
                read.unread("The balance '" + RowValues.fit(balText, 40) + "' couldn't be read.");
                return;
            }
            Boolean debit = a.debit();
            if (debit == null && drCrText != null) {
                String side = RowValues.drCr(drCrText);
                if (side == null) read.check("'" + RowValues.fit(drCrText, 20) + "' isn't Dr or Cr: the balance is taken the usual way round.");
                else debit = side.equals("DR");
            }
            if (debit != null) {
                BigDecimal asDebit = debit ? a.value().abs() : a.value().abs().negate();
                owed = wanted == Kind.SUPPLIER ? asDebit.negate() : asDebit;
            } else {
                owed = a.value();
            }
        } else if (debitText != null || creditText != null) {
            BigDecimal dr = side(debitText, "debit", read), cr = side(creditText, "credit", read);
            if (read.unread) return;
            BigDecimal asDebit = (dr == null ? BigDecimal.ZERO : dr.abs()).subtract(cr == null ? BigDecimal.ZERO : cr.abs());
            owed = wanted == Kind.SUPPLIER ? asDebit.negate() : asDebit;
        } else {
            return;
        }
        if (owed.abs().compareTo(RowValues.MAX_AMOUNT) > 0) {
            read.unread("The balance " + owed.abs().toPlainString() + " is too large.");
            return;
        }
        // Kept signed here: a bill-wise list's rows are added up first (finish), then an advance is 0.
        read.values.put("balance", RowValues.rupees(owed));
    }

    private static BigDecimal side(String text, String what, Read read) {
        if (text == null) return null;
        RowValues.Amount a = RowValues.amount(text);
        if (a == null) {
            read.unread("The " + what + " '" + RowValues.fit(text, 40) + "' couldn't be read.");
            return null;
        }
        return a.value();
    }

    /** Which list a group is: debtors and customers, creditors and suppliers, neither (bank, taxes...), or any other name. */
    private static Kind kindOf(String group) {
        String g = group == null ? "" : group.toLowerCase(java.util.Locale.ROOT);
        if (g.contains("debtor") || g.contains("customer") || g.contains("receivable")) return Kind.CUSTOMER;
        if (g.contains("creditor") || g.contains("supplier") || g.contains("vendor") || g.contains("payable")) return Kind.SUPPLIER;
        if (NOT_PARTIES.matcher(g).find()) return Kind.OTHER;
        return Kind.ANY;
    }

    private static void put(Read read, String key, String value) {
        if (value != null) read.values.put(key, value);
    }

    @Override
    InterpretedRows finish(Context ctx, List<ImportRow> rows) {
        // A bill-wise list: one account on several rows. Their balances go to its first row.
        Map<String, Integer> firstAt = new LinkedHashMap<>();
        List<ImportRow> out = new ArrayList<>(rows);
        Map<Integer, BigDecimal> added = new LinkedHashMap<>();
        Map<Integer, Integer> rowsOf = new LinkedHashMap<>();
        for (int i = 0; i < out.size(); i++) {
            ImportRow r = out.get(i);
            if (r.status() != ImportRow.Status.OK && r.status() != ImportRow.Status.CHECK) continue;
            if (!(r.values().get("name") instanceof String n)) continue;
            // An AI-read group isn't part of the key: a group read on one row of a bill-wise list and
            // not the next mustn't make one account two.
            String key = RowValues.key(n) + "|" + RowValues.key(ctx.vision ? null : (String) r.values().get("group"));
            Integer first = firstAt.putIfAbsent(key, i);
            if (first == null) continue;
            ImportRow f = out.get(first);
            Object m1 = f.values().get("mobile"), m2 = r.values().get("mobile");
            List<String> notes = new ArrayList<>(r.notes());
            if (m1 != null && m2 != null && !Objects.equals(m1, m2)) {
                notes.add("The same name as row " + (f.row() + 1) + " with another mobile: check they're two people.");
                out.set(i, new ImportRow(r.row(), r.page(), ImportRow.Status.CHECK, r.values(), r.raw(), notes, r.match()));
                continue;
            }
            BigDecimal b = r.values().get("balance") instanceof BigDecimal x ? x : BigDecimal.ZERO;
            added.merge(first, b, BigDecimal::add);
            rowsOf.merge(first, 1, Integer::sum);
            notes.add("The same account as row " + (f.row() + 1) + ": its balance is added there.");
            out.set(i, new ImportRow(r.row(), r.page(), ImportRow.Status.SKIPPED_TOTAL, r.values(), r.raw(), notes, r.match()));
        }
        added.forEach((i, extra) -> {
            ImportRow f = out.get(i);
            Map<String, Object> values = new LinkedHashMap<>(f.values());
            BigDecimal b = f.values().get("balance") instanceof BigDecimal x ? x : BigDecimal.ZERO;
            if (extra.signum() != 0 || values.containsKey("balance")) values.put("balance", RowValues.rupees(b.add(extra)));
            List<String> notes = new ArrayList<>(f.notes());
            notes.add("Balance added up from " + (rowsOf.get(i) + 1) + " rows (a bill-wise list).");
            out.set(i, new ImportRow(f.row(), f.page(), f.status(), values, f.raw(), notes, f.match()));
        });
        // What's owed is ≥ 0: an account's advance (its rows added up) starts at 0, with a note.
        out.replaceAll(PartyRows::noAdvance);
        return new InterpretedRows(out, null, List.of());
    }

    /** A row fixed by hand (read again, with no finish): its advance starts at 0 too, with the note. */
    @Override
    public ImportRow fix(ImportTarget target, ImportRow row, Map<String, String> typed) {
        return noAdvance(super.fix(target, row, typed));
    }

    /** A row's negative balance (an advance) as 0, with a note unless it was added to another row. */
    private static ImportRow noAdvance(ImportRow r) {
        if (!(r.values().get("balance") instanceof BigDecimal b) || b.signum() >= 0) return r;
        Map<String, Object> values = new LinkedHashMap<>(r.values());
        values.put("balance", RowValues.rupees(BigDecimal.ZERO));
        List<String> notes = new ArrayList<>(r.notes());
        if (r.status() != ImportRow.Status.SKIPPED_TOTAL) {
            notes.add("It has an advance of " + rupees(b.abs()) + ". Munim doesn't hold advances, so its balance starts at 0.");
        }
        return new ImportRow(r.row(), r.page(), r.status(), values, r.raw(), notes, r.match());
    }
}
