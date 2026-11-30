package com.server.importing.rows;

import com.server.util.Quantities;

import java.math.BigDecimal;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Tally's compound units ("Box of 12 Nos"), as the Tally and Busy readers keep them (30 Oct 2026):
 * the product is kept and billed in one of the two units, the one its stock is written in, and
 * nothing is converted between them. Ported from {@code TallyXmlReader.keptUnit}, {@code
 * compoundQuantity}, {@code openingStock} and {@code ratePer} (package-private there) so Stage 4
 * reads them the same way.
 */
final class CompoundUnits {

    /** "Box of 12 Nos": a main unit, how many loose ones it holds, the loose unit. */
    private static final Pattern COMPOUND = Pattern.compile("(?i)^(.+?)\\s+of\\s+(\\d+(?:\\.\\d+)?)\\s+(.+)$");
    /** Tally's "10-6 Box": 10 boxes and 6 loose ones. */
    private static final Pattern DASHED = Pattern.compile("^(-?\\d[\\d,]*(?:\\.\\d+)?)\\s*-\\s*(\\d+(?:\\.\\d+)?)(?:\\s|$)");
    private static final String NUMBER = "(-?\\d[\\d,]*(?:\\.\\d+)?)";

    private CompoundUnits() {
    }

    /** A compound unit read. */
    record Compound(String main, BigDecimal per, String sub) {
        /** Which of the two units {@code text} names ("box" or "Box of 12 Nos" → main, "Nos" → sub), as spelt here; null for neither. */
        String named(String text) {
            if (text == null) return null;
            String t = text.trim();
            if (t.endsWith(".")) t = t.substring(0, t.length() - 1).trim();
            if (t.equalsIgnoreCase(main)) return main;
            if (t.equalsIgnoreCase(sub)) return sub;
            Compound c = of(t);
            return c != null && c.main().equalsIgnoreCase(main) && c.sub().equalsIgnoreCase(sub) ? main : null;
        }
    }

    /** The unit a compound-unit item is kept in, and why. */
    record Kept(String unit, String why) {
    }

    /** Stock as written: the number, the unit it's in (null for a bare number), the loose pieces of the other unit. */
    record Stock(BigDecimal quantity, String unit, BigDecimal loose) {
    }

    /** "Box of 12 Nos" read, or null for a simple unit or none. */
    static Compound of(String unit) {
        if (unit == null || unit.length() > 60) return null;
        Matcher m = COMPOUND.matcher(unit.trim());
        if (!m.matches() || m.group(2).length() > RowValues.MAX_NUMBER_CHARS) return null;
        return new Compound(m.group(1).trim(), new BigDecimal(m.group(2)), m.group(3).trim());
    }

    /** The unit of a rate as written ("4.50/Nos" → "Nos"); null when it names none. */
    static String rateUnit(String raw) {
        String s = RowValues.clean(raw);
        if (s == null) return null;
        int slash = s.indexOf('/');
        if (slash < 0 || s.substring(slash).startsWith("/-")) return null;
        return RowValues.clean(s.substring(slash + 1));
    }

    /**
     * Which unit the item is kept in: the one its stock names ("30 Nos" → Nos; "10 Box", "10-6 Box"
     * → Box), else the one a rate is per ("4.50/Nos" → Nos), else the main unit.
     */
    static Kept kept(Compound unit, String stock, List<String[]> rates) {
        Stock q = stock(stock, unit);
        if (q != null && q.unit() != null) return new Kept(q.unit(), "its stock '" + stock.trim() + "' is in " + q.unit());
        for (String[] r : rates) {
            String per = unit.named(rateUnit(r[1]));
            RowValues.Amount a = RowValues.amount(r[1]);
            if (per != null && a != null && a.value().signum() > 0) {
                return new Kept(per, "its " + r[0] + " " + RowValues.clean(r[1]) + " is per " + per);
            }
        }
        return new Kept(unit.main(), unit.main() + " is its main unit");
    }

    /** "10-6 Box", "10 Box 6 Nos", "10 Box", "30 Nos", "10"; null when there's no number. */
    static Stock stock(String raw, Compound unit) {
        if (raw == null) return null;
        String s = RowValues.asciiDigits(raw.trim());
        if (s.length() > RowValues.MAX_VALUE_CHARS) return null;
        String main = Pattern.quote(unit.main()), sub = Pattern.quote(unit.sub());
        String inMain = main + "(?:\\s+of\\s+\\d+(?:\\.\\d+)?\\s+" + sub + ")?";
        Matcher dashed = DASHED.matcher(s);
        if (dashed.find()) return stock(dashed.group(1), unit.main(), dashed.group(2));
        Matcher both = Pattern.compile("(?i)^" + NUMBER + "\\s*" + inMain + "\\s+(\\d+(?:\\.\\d+)?)\\s*" + sub + "\\.?$").matcher(s);
        if (both.find()) return stock(both.group(1), unit.main(), both.group(2));
        Matcher whole = Pattern.compile("(?i)^" + NUMBER + "\\s*" + inMain + "\\.?$").matcher(s);
        if (whole.find()) return stock(whole.group(1), unit.main(), null);
        Matcher loose = Pattern.compile("(?i)^" + NUMBER + "\\s*" + sub + "\\.?$").matcher(s);
        if (loose.find()) return stock(loose.group(1), unit.sub(), null);
        BigDecimal n = RowValues.number(s);
        return n == null ? null : new Stock(n, null, BigDecimal.ZERO);
    }

    private static Stock stock(String number, String unit, String loose) {
        BigDecimal n = RowValues.number(number);
        if (n == null) return null;
        BigDecimal l = loose == null ? null : RowValues.number(loose);
        return new Stock(n, unit, l == null ? BigDecimal.ZERO : l);
    }

    /**
     * Opening stock in the kept unit: written in it, as it is; in both ("10-6 Box"), the whole
     * boxes, with a note that the loose ones are left out; in the other unit, 0 with a note. Null
     * when it has no number.
     */
    static BigDecimal openingStock(String raw, Compound unit, Kept kept, List<String> notes) {
        Stock q = stock(raw, unit);
        if (q == null) return null;
        String s = raw.trim();
        if (q.unit() != null && !q.unit().equals(kept.unit())) {
            notes.add("Stock '" + s + "' is in " + q.unit() + ", but the item is kept in " + kept.unit() + " (" + kept.why()
                    + "). Munim doesn't convert between units, so it's left out.");
            return BigDecimal.ZERO;
        }
        if (q.quantity().signum() >= 0 && q.loose().signum() > 0) {
            notes.add("Stock '" + s + "' is " + Quantities.format(q.quantity()) + " " + unit.main() + " and "
                    + Quantities.format(q.loose()) + " " + unit.sub() + ". Munim keeps it in " + unit.main()
                    + " only, so the loose " + unit.sub() + " are left out.");
        }
        return q.quantity();
    }

    /**
     * A rate kept only when it's per the kept unit or names none ("4.00/Nos" for an item kept in
     * Nos); per the other unit it's left out with a note (null).
     */
    static BigDecimal ratePer(BigDecimal rate, String raw, Compound unit, Kept kept, String what, List<String> notes) {
        if (rate == null) return null;
        String per = unit.named(rateUnit(raw));
        if (per == null || per.equals(kept.unit())) return rate;
        notes.add("Its " + what + " " + RowValues.clean(raw) + " is for one " + per + ", but the item is kept in "
                + kept.unit() + ". Munim doesn't convert between units, so the " + what + " is left out.");
        return null;
    }
}
