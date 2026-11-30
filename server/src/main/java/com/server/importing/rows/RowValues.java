package com.server.importing.rows;

import com.server.util.Quantities;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.text.Normalizer;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeFormatterBuilder;
import java.time.format.DateTimeParseException;
import java.time.format.ResolverStyle;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Reading one cell for Stage 4, the way traders' files and photos really write values: Indian
 * grouping ("1,25,000.50"), ₹/Rs, Dr/Cr, brackets, "/-", lakh, Devanagari digits ("१२"), a unit
 * after a quantity ("60 PC") or a rate ("105.00/PC"). Nothing here throws: a value that can't be
 * read is null, and the interpreter decides what that means for the row. Every number is bounded
 * before it is used (a long run of digits is never parsed; nothing above the column sizes passes).
 * <p>
 * The same rules as {@code service.ImportValues} (Tally and Busy reports), which is package-private
 * to the old readers; kept here so Stage 4 doesn't depend on them.
 */
public final class RowValues {

    /** The largest balance kept (the money columns hold 11 digits before the point). */
    public static final BigDecimal MAX_AMOUNT = new BigDecimal("99999999999");
    /** The largest price or line amount: numeric(10,2), Rs 9,99,99,999.99 (Amounts.MAX_LINE). */
    public static final BigDecimal MAX_LINE = new BigDecimal("99999999.99");
    /** The largest stock for one product in one godown (as the Tally and Busy readers). */
    public static final BigDecimal MAX_STOCK = new BigDecimal("100000000");
    /** The largest quantity on one bill or purchase line (Quantities.MAX, 1 crore). */
    public static final BigDecimal MAX_LINE_QTY = Quantities.MAX;
    /** The longest number read, sign, commas and point included; a longer one is never parsed. */
    static final int MAX_NUMBER_CHARS = 40;
    /** The longest cell read as a value at all; past this it is text, never a number or a date. */
    static final int MAX_VALUE_CHARS = 80;

    /**
     * Put in front of a vision line's text (the last column of a {@code VisionRead} table) when the
     * model said it couldn't read the line with confidence: Stage 4 then leaves the row UNREAD, never
     * guessed, and the owner sees why in its raw cells.
     */
    public static final String UNCLEAR_LINE = "(unclear) ";

    private static final Pattern CONTROL = Pattern.compile("[\\x00-\\x1F\\x7F\\u200B-\\u200D\\u2060\\uFEFF]");
    private static final Pattern NUMBER = Pattern.compile("\\d[\\d,]*(?:\\.\\d+)?|\\.\\d+");
    /** Dr or Cr at the end ("1,234.00 Dr", "1234Cr.") or the start ("Dr 1,234"); also नामे (Dr) and जमा (Cr). */
    private static final Pattern DR_CR_END = Pattern.compile("(?i)(?:^|[\\s\\d.)])(dr|cr|नामे|जमा)\\.?\\s*$");
    private static final Pattern DR_CR_START = Pattern.compile("(?i)^\\s*(dr|cr|नामे|जमा)\\.?\\s+");
    /** What may sit around an amount: currency, "/-", "only", a lakh or thousand multiplier, a "per unit". */
    private static final Pattern CURRENCY = Pattern.compile("(?i)₹|\\binr\\b|\\brs\\b\\.?|\\brupees?\\b|/-|\\bonly\\b|रु\\.?|रुपये");
    private static final Pattern MULTIPLIER = Pattern.compile("(?i)^(.*?\\d)\\s*(lakhs?|lacs?|lac|l|k|thousand|crores?)\\.?$");
    /** A quantity, then perhaps a unit: "60 PC", "60PC", "12.5 kg", "1,200 Nos.", "6 बोरी". */
    private static final Pattern QTY = Pattern.compile("^([-+]?\\s*\\d[\\d,]*(?:\\.\\d+)?|[-+]?\\.\\d+)\\s*([\\p{L}][\\p{L}\\p{M}. ]{0,19})?$");
    /** A unit as written: letters (any script), with dots ("Nos."), at most 20 characters. */
    private static final Pattern UNIT = Pattern.compile("^[\\p{L}][\\p{L}\\p{M}. ]{0,19}$");
    private static final Pattern PERCENT = Pattern.compile("^(\\d{1,3}(?:\\.\\d+)?)\\s*%?$");
    private static final Pattern GSTIN = Pattern.compile("^\\d{2}[A-Z]{5}\\d{4}[A-Z][1-9A-Z]Z[0-9A-Z]$");
    private static final Pattern PIN = Pattern.compile("^[1-9]\\d{5}$");
    private static final Pattern BARCODE = Pattern.compile("^[0-9A-Za-z][0-9A-Za-z\\-./]{0,49}$");
    private static final LocalDate EARLIEST = LocalDate.of(1990, 1, 1);
    private static final List<DateTimeFormatter> DATES = List.of(
            pattern("d/M/uuuu"), pattern("d-M-uuuu"), pattern("d.M.uuuu"),
            pattern("d/M/uu"), pattern("d-M-uu"), pattern("d.M.uu"),
            pattern("uuuu-M-d"), pattern("uuuu/M/d"),
            text("d-MMM-uuuu"), text("d-MMM-uu"), text("d MMM uuuu"), text("d MMM uu"), text("d/MMM/uuuu"),
            text("d-MMMM-uuuu"), text("d MMMM uuuu"), text("MMM d, uuuu"), text("MMMM d, uuuu"));

    private RowValues() {
    }

    /** An amount with the side it was written on: Dr (true), Cr (false) or neither (null). */
    public record Amount(BigDecimal value, Boolean debit) {
    }

    /** A quantity, and the unit written after it (upper case), or null. */
    public record Qty(BigDecimal value, String unit) {
    }

    // ------------------------------------------------------------------ text

    /**
     * Text as stored: control characters (Tally's \u0004), zero-width spaces and no-break spaces
     * removed, spaces collapsed, NFC; a leading ' (Excel's text marker, and the CSV formula guard)
     * dropped. Null when nothing is left.
     */
    public static String clean(String raw) {
        if (raw == null) return null;
        String s = CONTROL.matcher(raw).replaceAll(" ");
        s = s.replace(' ', ' ').replace(' ', ' ').replaceAll("\\s+", " ").trim();
        if (s.startsWith("'")) s = s.substring(1).trim();
        s = Normalizer.normalize(s, Normalizer.Form.NFC);
        return s.isEmpty() ? null : s;
    }

    /** At most {@code max} characters. */
    public static String fit(String s, int max) {
        if (s == null || s.length() <= max) return s;
        return s.substring(0, max).trim();
    }

    /** A name as compared for repeats: case, spacing and Unicode form don't matter. */
    public static String key(String name) {
        if (name == null) return "";
        return Normalizer.normalize(name, Normalizer.Form.NFC).toLowerCase(Locale.ROOT).replaceAll("\\s+", " ").trim();
    }

    /** Digits of any script as ASCII ("१२३" → "123"); everything else as it is. */
    static String asciiDigits(String s) {
        if (s == null) return null;
        StringBuilder out = null;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c > 127 && Character.isDigit(c)) {
                if (out == null) out = new StringBuilder(s.substring(0, i));
                out.append((char) ('0' + Character.digit(c, 10)));
            } else if (out != null) {
                out.append(c);
            }
        }
        return out == null ? s : out.toString();
    }

    // ------------------------------------------------------------------ numbers

    /**
     * A plain number as written ("1,25,000.50", "१२", "-3", "(45)"), the whole cell and nothing else
     * but grouping; null otherwise, past {@link #MAX_NUMBER_CHARS}, or above {@link #MAX_AMOUNT}.
     */
    static BigDecimal number(String raw) {
        String s = clean(raw);
        if (s == null || s.length() > MAX_VALUE_CHARS) return null;
        s = asciiDigits(s).replace('−', '-').replace('–', '-');
        boolean negative = false;
        if (s.startsWith("(") && s.endsWith(")")) {
            negative = true;
            s = s.substring(1, s.length() - 1).trim();
        }
        if (s.startsWith("-")) {
            negative = !negative;
            s = s.substring(1).trim();
        } else if (s.startsWith("+")) {
            s = s.substring(1).trim();
        }
        if (s.endsWith("-")) s = s.substring(0, s.length() - 1).trim(); // "1,250-": the dash ends the amount
        Matcher m = NUMBER.matcher(s);
        if (!m.matches() || s.length() > MAX_NUMBER_CHARS) return null;
        if (!groupingOk(s)) return null;
        try {
            BigDecimal v = new BigDecimal(s.replace(",", ""));
            if (v.abs().compareTo(MAX_AMOUNT) > 0) return null;
            return negative ? v.negate() : v;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /**
     * Commas only as grouping, Indian or Western: "1,25,000" and "125,000" read, "1,2" and "12,34,5"
     * don't (two numbers glued, or a European decimal comma).
     */
    private static boolean groupingOk(String s) {
        int dot = s.indexOf('.');
        String whole = dot < 0 ? s : s.substring(0, dot);
        if (whole.indexOf(',') < 0) return true;
        String[] parts = whole.split(",", -1);
        if (parts[0].isEmpty() || parts[0].length() > 3) return false;
        if (parts[parts.length - 1].length() != 3) return false;
        for (int i = 1; i < parts.length - 1; i++) {
            if (parts[i].length() != 2 && parts[i].length() != 3) return false;
        }
        return true;
    }

    /**
     * An amount: "-1,23,456.50", "1234.50 Dr", "(1,234.00)", "₹ 1,234/-", "Rs. 1,234 Cr", "1.5 lakh",
     * "-$85 @ ₹ 83/$ = -₹ 705500.00" (the rupee part), "105.00/PC" (a rate per unit: the number).
     * Null when it isn't one number with only these around it, or above {@link #MAX_AMOUNT}.
     */
    public static Amount amount(String raw) {
        String s = clean(raw);
        if (s == null || s.length() > MAX_VALUE_CHARS) return null;
        // Devanagari (any script's) digits first: "१.५ lakh" and "१२००Dr" need ASCII digits for the
        // multiplier and Dr/Cr patterns, as ImportValues.amount reads them.
        s = asciiDigits(s);
        int eq = s.lastIndexOf('=');
        if (eq >= 0) s = s.substring(eq + 1).trim(); // a forex amount: the rupee part
        Boolean debit = null;
        Matcher end = DR_CR_END.matcher(s);
        Matcher start = DR_CR_START.matcher(s);
        if (end.find()) {
            debit = isDebitWord(end.group(1));
            s = s.substring(0, end.start(1)).trim();
        } else if (start.find()) {
            debit = isDebitWord(start.group(1));
            s = s.substring(start.end()).trim();
        }
        int slash = s.indexOf('/');
        if (slash > 0 && !s.substring(slash).startsWith("/-")) {
            String per = s.substring(slash + 1).trim();
            if (per.isEmpty() || UNIT.matcher(per).matches()) s = s.substring(0, slash).trim(); // "105.00/PC"
        }
        s = CURRENCY.matcher(s).replaceAll(" ").replaceAll("\\s+", " ").trim();
        if (s.startsWith("(-)")) s = "-" + s.substring(3).trim(); // Tally's "(-)0.40"
        else if (s.startsWith("(+)")) s = s.substring(3).trim();
        if (s.startsWith("- ")) s = "-" + s.substring(2);
        BigDecimal multiplier = BigDecimal.ONE;
        Matcher mult = MULTIPLIER.matcher(s);
        if (mult.matches()) {
            String word = mult.group(2).toLowerCase(Locale.ROOT);
            multiplier = word.startsWith("cr") ? new BigDecimal("10000000")
                    : word.startsWith("l") ? new BigDecimal("100000") : new BigDecimal("1000");
            s = mult.group(1).trim();
        }
        BigDecimal v = number(s);
        if (v == null) return null;
        v = v.multiply(multiplier);
        if (v.abs().compareTo(MAX_AMOUNT) > 0) return null;
        return new Amount(v.setScale(Math.min(Math.max(v.stripTrailingZeros().scale(), 2), 4), RoundingMode.HALF_UP), debit);
    }

    private static boolean isDebitWord(String w) {
        String l = w.toLowerCase(Locale.ROOT);
        return l.equals("dr") || l.equals("नामे");
    }

    /** Money as stored: rupees to the paisa (half up). */
    static BigDecimal rupees(BigDecimal v) {
        return v.setScale(2, RoundingMode.HALF_UP);
    }

    /**
     * A quantity: "60", "60 PC", "60PC", "12.5 kg", "1,200 Nos.", "१२ बोरी". Null when the cell isn't a
     * number with perhaps a unit after it ("6 x 10", "abc", "12-13").
     */
    public static Qty quantity(String raw) {
        String s = clean(raw);
        if (s == null || s.length() > MAX_VALUE_CHARS) return null;
        s = asciiDigits(s).replace('−', '-');
        Matcher m = QTY.matcher(s);
        if (!m.matches()) return null;
        BigDecimal v = number(m.group(1).replace(" ", ""));
        if (v == null) return null;
        String unit = m.group(2) == null ? null : unit(m.group(2));
        return new Qty(v, unit);
    }

    /** A unit as stored: upper case, a trailing dot dropped ("Nos." → "NOS"); null if it isn't one. */
    public static String unit(String raw) {
        String s = clean(raw);
        if (s == null) return null;
        if (s.endsWith(".")) s = s.substring(0, s.length() - 1).trim();
        if (s.isEmpty() || s.length() > 20 || !UNIT.matcher(s).matches()) return null;
        return s.toUpperCase(Locale.ROOT);
    }

    /** A percentage from 0 up to (not including) 100: "50", "50%", "60.40 %". Null otherwise. */
    public static BigDecimal percent(String raw) {
        String s = clean(raw);
        if (s == null || s.length() > 20) return null;
        Matcher m = PERCENT.matcher(asciiDigits(s));
        if (!m.matches()) return null;
        BigDecimal v = new BigDecimal(m.group(1));
        return v.compareTo(new BigDecimal("100")) >= 0 ? null : v;
    }

    // ------------------------------------------------------------------ identity

    /**
     * An Indian mobile number: 10 digits starting 6–9; "+91 98765 43210" and "098765-43210" read. A
     * landline with its STD code ("0731-2345678") doesn't. With two numbers in the cell
     * ("98765 43210, 98260 12345"), the first.
     */
    public static String mobile(String raw) {
        String s = clean(raw);
        if (s == null || s.length() > MAX_VALUE_CHARS) return null;
        s = asciiDigits(s);
        for (String part : s.split("[,;|]|\\s/\\s")) {
            String p = part.trim();
            if (p.matches("0\\d{2,4}[-\\s/]+\\d{6,8}")) continue;
            String digits = p.replaceAll("\\D", "");
            if (digits.length() == 12 && digits.startsWith("91")) digits = digits.substring(2);
            else if (digits.length() == 11 && digits.startsWith("0")) digits = digits.substring(1);
            if (digits.length() == 10 && digits.charAt(0) >= '6') return digits;
        }
        return null;
    }

    /** Whether the cell holds more than one mobile number (the second is left out). */
    static boolean severalMobiles(String raw) {
        String s = clean(raw);
        if (s == null) return false;
        int found = 0;
        for (String part : asciiDigits(s).split("[,;|]|\\s/\\s")) {
            if (mobile(part) != null) found++;
        }
        return found > 1;
    }

    /** A GSTIN, upper case, with its check character right; null otherwise. */
    public static String gstin(String raw) {
        String s = clean(raw);
        if (s == null) return null;
        s = s.replace(" ", "").toUpperCase(Locale.ROOT);
        if (!GSTIN.matcher(s).matches()) return null;
        return checkCharacter(s.substring(0, 14)) == s.charAt(14) ? s : null;
    }

    /** GSTN's check character: base 36, weights alternating 1 and 2. */
    static char checkCharacter(String first14) {
        String chars = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZ";
        int sum = 0;
        for (int i = 0; i < first14.length(); i++) {
            int v = chars.indexOf(first14.charAt(i)) * (i % 2 == 0 ? 1 : 2);
            sum += v / 36 + v % 36;
        }
        return chars.charAt((36 - sum % 36) % 36);
    }

    /** A PIN code: 6 digits, the first 1–9 ("452 001" reads). Null otherwise. */
    public static String pin(String raw) {
        String s = clean(raw);
        if (s == null) return null;
        s = asciiDigits(s).replace(" ", "");
        if (s.endsWith(".0")) s = s.substring(0, s.length() - 2); // a spreadsheet number
        return PIN.matcher(s).matches() ? s : null;
    }

    /** A barcode: digits (EAN/UPC) or a short code, at most 50 characters; a spreadsheet's "8.90123E+12" doesn't read. */
    public static String barcode(String raw) {
        String s = clean(raw);
        if (s == null) return null;
        s = asciiDigits(s).replace(" ", "");
        if (s.matches("\\d+\\.0")) s = s.substring(0, s.length() - 2);
        return BARCODE.matcher(s).matches() ? s : null;
    }

    /** "DR" or "CR" from Dr, Cr, D, C, Debit, Credit, नामे, जमा; null otherwise. */
    public static String drCr(String raw) {
        String s = clean(raw);
        if (s == null) return null;
        String l = s.toLowerCase(Locale.ROOT).replace(".", "").trim();
        return switch (l) {
            case "dr", "d", "debit", "deb", "नामे", "डेबिट" -> "DR";
            case "cr", "c", "credit", "जमा", "क्रेडिट" -> "CR";
            default -> null;
        };
    }

    /** A paid marker: ✓, yes, paid, received, जमा... true; no, unpaid, बाकी... false; null otherwise. */
    public static Boolean flag(String raw) {
        String s = clean(raw);
        if (s == null) return null;
        String l = s.toLowerCase(Locale.ROOT).replace(".", "").trim();
        if (l.matches("[✓✔☑√]+")) return true;
        return switch (l) {
            case "yes", "y", "paid", "received", "done", "true", "1", "हाँ", "हां", "जमा", "प्राप्त", "वसूल", "चुकता" -> true;
            case "no", "n", "unpaid", "pending", "due", "false", "0", "नहीं", "बाकी", "बकाया" -> false;
            default -> null;
        };
    }

    // ------------------------------------------------------------------ dates

    /**
     * A date as written in India, day first ("12/10/26", "12-Oct-2026", "2026-10-12"), or an Excel
     * serial (a whole number from 32874, 1 Jan 1990, up to today's). Null for none, one that can't
     * be, one before 1990 or one after {@code today}.
     */
    public static LocalDate date(String raw, LocalDate today) {
        String s = clean(raw);
        if (s == null || s.length() > 40) return null;
        s = asciiDigits(s);
        LocalDate d = null;
        if (s.matches("\\d{5}(?:\\.0+)?")) {
            int serial = Integer.parseInt(s.replaceAll("\\..*", ""));
            d = LocalDate.of(1899, 12, 30).plusDays(serial);
        } else {
            String t = s.replaceAll("(?i)(\\d)(st|nd|rd|th)\\b", "$1");
            for (DateTimeFormatter f : DATES) {
                try {
                    d = LocalDate.parse(t, f);
                    break;
                } catch (DateTimeParseException ignored) {
                    // the next way of writing it
                }
            }
        }
        if (d == null || d.isBefore(EARLIEST) || d.isAfter(today)) return null;
        return d;
    }

    private static DateTimeFormatter pattern(String p) {
        return DateTimeFormatter.ofPattern(p, Locale.ROOT).withResolverStyle(ResolverStyle.STRICT);
    }

    private static DateTimeFormatter text(String p) {
        return new DateTimeFormatterBuilder().parseCaseInsensitive().appendPattern(p).toFormatter(Locale.ENGLISH)
                .withResolverStyle(ResolverStyle.STRICT);
    }
}
