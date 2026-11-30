package com.server.importing.rows;

import com.server.importing.ImportRow;
import com.server.importing.ImportTarget;
import com.server.importing.InterpretedRows;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Import Dues' rows (a dues register, a khata, a customer list's balances): customer, mobile, bill
 * number, date, amount, paid marker, as {@code DuesPhotoReader} reads a photo's lines.
 * <ul>
 *   <li>the amount is what is still owed, above 0 and at most ₹10 crore (a single bill above that is
 *       a misread: UNREAD); 0 or an advance (Cr, or below 0) isn't a due and is left out, with a note;</li>
 *   <li>a line marked paid (a ✓, "paid", जमा, in its Paid column or its text) is CHECK: it may be paid
 *       only in part, which is never guessed (owner, 30 Oct 2026);</li>
 *   <li>a date that can't be one is left out (CHECK); the same customer, bill and amount twice is CHECK.</li>
 * </ul>
 */
@Component
public class DuesRows extends TableRows {

    /** A single bill above Rs 10 crore is a misread (DuesPhotoReader.MAX_AMOUNT). */
    static final BigDecimal MAX_DUE = new BigDecimal("100000000");

    /** As DuesPhotoReader.PAID: a tick or a paid word in the line as seen. */
    private static final Pattern PAID = Pattern.compile(
            "[✓✔☑√]|(?<![\\p{L}\\p{M}])(?:paid|received|जमा|प्राप्त|वसूल|चुकता)(?![\\p{L}\\p{M}])",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);

    @Override
    public Set<ImportTarget> targets() {
        return EnumSet.of(ImportTarget.DUES);
    }

    @Override
    void read(Context ctx, int row, Map<String, String> texts, String lineText, Read read) {
        String name = name(texts.get("customer_name"), 150, ctx, read);
        if (name != null) read.values.put("customer_name", name);

        String mobileText = texts.get("mobile");
        if (mobileText != null) {
            String mobile = RowValues.mobile(mobileText);
            if (mobile == null) read.check("'" + RowValues.fit(mobileText, 30) + "' isn't a 10-digit mobile number, so it's left out.");
            else read.values.put("mobile", mobile);
        }
        String reference = RowValues.fit(RowValues.asciiDigits(RowValues.clean(texts.get("reference"))), 60);
        if (reference != null) read.values.put("reference", reference);
        String dateText = texts.get("date");
        if (dateText != null) {
            var date = RowValues.date(dateText, ctx.today);
            if (date == null) read.check("The date '" + RowValues.fit(dateText, 30) + "' isn't one, so it's left out.");
            else read.values.put("date", date);
        }

        String amountText = texts.get("amount");
        if (amountText == null) {
            read.unread("No amount.");
        } else {
            RowValues.Amount a = RowValues.amount(amountText);
            if (a == null) {
                read.unread("The amount '" + RowValues.fit(amountText, 40) + "' couldn't be read.");
            } else {
                BigDecimal owed = Boolean.FALSE.equals(a.debit()) ? a.value().abs().negate() : a.value();
                if (owed.compareTo(MAX_DUE) > 0) {
                    read.unread("The amount " + owed.toPlainString() + " is too large for one bill.");
                } else if (owed.signum() == 0) {
                    read.skip = true;
                    read.note("Left out: nothing is owed (0).");
                } else if (owed.signum() < 0) {
                    read.skip = true;
                    read.note("Left out: an advance of " + rupees(owed.abs()) + ", not a due.");
                } else {
                    read.values.put("amount", RowValues.rupees(owed));
                }
            }
        }

        Boolean paid = null;
        String paidText = texts.get("paid");
        if (paidText != null) {
            paid = RowValues.flag(paidText);
            if (paid == null) read.check("'" + RowValues.fit(paidText, 20) + "' isn't a paid mark: check it.");
        }
        if (paid == null && lineText != null && PAID.matcher(lineText).find()) paid = true;
        if (paid != null) read.values.put("paid", paid);
        if (Boolean.TRUE.equals(paid)) read.check("Marked paid: check what is still owed.");
    }

    @Override
    InterpretedRows finish(Context ctx, List<ImportRow> rows) {
        Map<String, Integer> seen = new HashMap<>();
        List<ImportRow> out = new ArrayList<>(rows.size());
        for (ImportRow r : rows) {
            if (r.status() == ImportRow.Status.OK || r.status() == ImportRow.Status.CHECK) {
                String key = RowValues.key((String) r.values().get("customer_name")) + "|" + r.values().get("reference")
                        + "|" + r.values().get("amount");
                Integer first = seen.putIfAbsent(key, r.row());
                if (first != null) {
                    List<String> notes = new ArrayList<>(r.notes());
                    notes.add("The same customer, bill and amount as row " + (first + 1) + ": check it isn't there twice.");
                    r = new ImportRow(r.row(), r.page(), ImportRow.Status.CHECK, r.values(), r.raw(), notes, r.match());
                }
            }
            out.add(r);
        }
        return new InterpretedRows(out, null, List.of());
    }
}
