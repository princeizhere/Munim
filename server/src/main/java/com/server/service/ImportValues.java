package com.server.service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.text.Normalizer;
import java.time.DateTimeException;
import java.time.LocalDate;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Reading values out of imported files the way traders' exports really write them
 * (see docs/research_notes/Tally and Busy data import): amounts with Indian grouping and a sign,
 * "Dr"/"Cr", brackets or a currency, "1.2 lakh", "5k", Devanagari digits; quantities with their
 * unit (" 50.500 kg", "60 PC", "5 bori"); rates per unit ("2.00/Nos"); names with Tally's
 * control-character markers; mobiles, GSTINs (checksum), PIN codes, HSN codes, dates, serials,
 * percentages and paid markers. Nothing here throws: a value that can't be read comes back null.
 * <p>
 * Used by the Busy/Tally readers and by the universal import's row reading ({@code importing/rows}).
 */
public final class ImportValues {

    /** The largest amount stored (the money columns hold 11 digits before the point). */
    public static final BigDecimal MAX_AMOUNT = new BigDecimal("99999999999");
    /** The largest stock accepted for one product in one godown. */
    public static final BigDecimal MAX_QUANTITY = new BigDecimal("100000000");
    /**
     * The longest number read, sign, commas and point included: no amount or quantity comes near
     * it (see Amounts), and reading a long run of digits as one takes time growing with its square,
     * so a longer one is never parsed.
     */
    public static final int MAX_NUMBER_CHARS = 40;
    /** The longest cell the value tests look at; anything longer is no single value. */
    private static final int MAX_CELL = 200;

    private static final Pattern NUMBER = Pattern.compile("-?\\d[\\d,]*(?:\\.\\d+)?|-?\\.\\d+");
    /** Dr/Cr after or before the number, in English or Hindi (नामे = Dr, जमा = Cr), as RowValues reads them. */
    private static final Pattern DR_CR = Pattern.compile("(?i)(?:^|[\\s\\d.)])(dr|cr|नामे|जमा)\\.?\\s*$|^\\s*(dr|cr|नामे|जमा)\\.?\\s");
    private static final Pattern CONTROL = Pattern.compile("[\\x00-\\x1F\\x7F\\u200B\\uFEFF]");
    /** "Box of 12 Nos": a main unit, how many loose ones it holds, the loose unit. */
    private static final Pattern COMPOUND = Pattern.compile("(?i)^(.+?)\\s+of\\s+(\\d+(?:\\.\\d+)?)\\s+(.+)$");
    /**
     * "1.2 lakh", "1.5 L", "5k", "2 thousand", "2 crore" right after the number (never "cr": that is
     * credit); the same words as RowValues, so the mapping and the saving read an amount alike.
     */
    private static final Pattern MULTIPLIER = Pattern.compile("(?i)^\\s*(lakhs?|lacs?|l|k|thousand|crores?)\\b");

    /**
     * Money as written: an optional sign or bracket, ₹/Rs/INR, digits with Indian or Western
     * grouping and up to 4 decimals, "lakh"/"k"/"crore", "/-", a closing bracket, Dr/Cr.
     */
    private static final Pattern MONEY = Pattern.compile("(?i)^[-−(]?\\s*(?:₹|rs\\.?|inr|रु\\.?|रू\\.?)?\\s*[-−]?"
            + "(?:\\d{1,3}(?:,\\d{2,3})+|\\d+)(?:\\.\\d{1,4})?"
            + "\\s*(?:lakhs?|lacs?|k|thousand|crores?)?\\s*(?:/-|-)?\\s*\\)?\\s*(?:dr|cr|नामे|जमा)?\\.?$");
    /** A sign that a number is money rather than a count: decimals, grouping, a currency, Dr/Cr, lakh. */
    private static final Pattern MONEY_MARK = Pattern.compile("(?i)\\.\\d{2}\\b|\\d,\\d|₹|rs|inr|रु|रू|\\b(?:dr|cr)\\.?$|(?:नामे|जमा)$|lakh|lac|/-");
    /** A quantity: a number, then maybe a unit word ("60 PC", "2.5kg", "12 Nos.", "5 बोरी"). */
    private static final Pattern QTY = Pattern.compile("^(-?\\d[\\d,]*(?:\\.\\d+)?|\\.\\d+)\\s*([\\p{L}\\p{M}.]{1,12})?$");
    private static final Pattern PIN = Pattern.compile("^[1-9]\\d{2}\\s?\\d{3}$");
    private static final Pattern HSN = Pattern.compile("^(?:\\d{4}|\\d{6}|\\d{8})$");
    private static final Pattern SERIAL = Pattern.compile("^(\\d{1,6})[.)]?$");
    private static final Pattern PERCENT = Pattern.compile("^(-?\\d+(?:\\.\\d+)?)\\s*%$");
    private static final Pattern PLAIN = Pattern.compile("^-?\\d+(?:\\.\\d+)?$");
    private static final Pattern GSTIN = Pattern.compile("^[0-9]{2}[A-Z]{5}[0-9]{4}[A-Z][1-9A-Z]Z[0-9A-Z]$");
    private static final Pattern DMY = Pattern.compile("^(\\d{1,2})[/.\\-](\\d{1,2})[/.\\-](\\d{2}|\\d{4})$");
    private static final Pattern YMD = Pattern.compile("^(\\d{4})[/.\\-](\\d{1,2})[/.\\-](\\d{1,2})$");
    private static final Pattern D_MON_Y = Pattern.compile("^(\\d{1,2})[\\s/.\\-]*([A-Za-z]{3,9})[\\s/.,\\-]*(\\d{2}|\\d{4})$");
    private static final Pattern MON_D_Y = Pattern.compile("^([A-Za-z]{3,9})[\\s.\\-]+(\\d{1,2}),?[\\s\\-]+(\\d{4})$");

    private static final Map<String, Integer> MONTHS = Map.ofEntries(
            Map.entry("jan", 1), Map.entry("feb", 2), Map.entry("mar", 3), Map.entry("apr", 4), Map.entry("may", 5),
            Map.entry("jun", 6), Map.entry("jul", 7), Map.entry("aug", 8), Map.entry("sep", 9), Map.entry("sept", 9),
            Map.entry("oct", 10), Map.entry("nov", 11), Map.entry("dec", 12));

    /**
     * Units goods are counted in, as traders write them (lower case, no dots): English, Tally/Busy
     * codes, Hinglish and Hindi.
     */
    public static final Set<String> UNITS = nfc(List.of(
            "pc", "pcs", "piece", "pieces", "nos", "no", "nr", "unit", "units", "u", "ea", "each",
            "kg", "kgs", "kilo", "kilos", "kilogram", "kilograms", "g", "gm", "gms", "gram", "grams", "gr", "mg",
            "l", "lt", "ltr", "ltrs", "litre", "litres", "liter", "liters", "ml",
            "box", "boxes", "bx", "bag", "bags", "bori", "bora", "boriya", "katta", "kattah", "sack", "sacks",
            "peti", "dabba", "dibba", "carton", "cartons", "ctn", "ctns", "case", "cases", "cs",
            "packet", "packets", "pkt", "pkts", "pack", "packs", "pk", "pouch", "sachet",
            "dozen", "doz", "dz", "dzn", "darjan", "quintal", "qtl", "ton", "tons", "tonne", "mt",
            "tin", "tins", "jar", "jars", "can", "cans", "bottle", "bottles", "btl", "bundle", "bundles", "bdl",
            "roll", "rolls", "set", "sets", "pair", "pairs", "pr", "mtr", "mtrs", "m", "meter", "meters", "metre",
            "metres", "ft", "feet", "sqft", "cm", "inch", "thaila", "thaili", "gaddi", "nag", "strip", "strips",
            "tab", "tabs", "tube", "drum", "drums", "crate", "crates", "tray", "trays", "kit", "ream", "gross",
            "किलो", "किग्रा", "केजी", "ग्राम", "लीटर", "लिटर", "मिली", "पीस", "नग", "बोरी", "बोरा", "कट्टा", "पेटी",
            "डिब्बा", "दर्जन", "पैकेट", "थैला", "थैली", "बंडल", "जोड़ा", "क्विंटल", "टन", "बोतल", "बॉक्स", "बैग",
            "मीटर", "गड्डी", "पुड़िया"));

    /** The words in NFC (as cells are compared), any repeats dropped. */
    private static Set<String> nfc(List<String> words) {
        return Set.copyOf(words.stream().map(w -> Normalizer.normalize(w, Normalizer.Form.NFC)).toList());
    }

    private static final Set<String> DEBIT = nfc(List.of("dr", "debit", "d", "नामे", "naame"));
    private static final Set<String> CREDIT = nfc(List.of("cr", "credit", "c", "जमा", "jama"));
    private static final Set<String> YES = nfc(List.of("yes", "y", "paid", "received", "done", "cleared", "settled",
            "true", "✓", "✔", "☑", "हाँ", "हां", "जमा", "jama", "chukta", "चुकता", "mila", "मिला", "ok"));
    private static final Set<String> NO = nfc(List.of("no", "n", "unpaid", "pending", "due", "false", "✗", "✘", "×", "x",
            "नहीं", "nahi", "baki", "baaki", "बाकी", "bakaya", "बकाया", "udhaar", "उधार", "-"));

    /** An amount as written, with whether it said Dr (true), Cr (false) or neither (null). */
    public record Amount(BigDecimal value, Boolean debit) {
        /** The amount as a debit: positive for Dr (or a negative Tally number), negative for Cr. */
        public BigDecimal asDebit(boolean negativeMeansDebit) {
            if (debit != null) return debit ? value.abs() : value.abs().negate();
            return negativeMeansDebit ? value.negate() : value;
        }
    }

    /** A quantity with the unit written after it ("60 PC" = 60, "PC"); unit null when none. */
    public record Quantity(BigDecimal value, String unit) {}

    private ImportValues() {
    }

    /**
     * "-1,23,456.50", "1234.50 Dr", "(1,234.00)", "₹ 1,234", "Rs. 1,234 Cr", "-$85 @ ₹ 83/$ = -₹ 705500.00",
     * "1.2 lakh", "5k", "१२,५००". Null for blank text or no number at all; also null above {@link #MAX_AMOUNT}.
     */
    public static Amount amount(String raw) {
        String s = clean(raw);
        if (s == null) return null;
        s = asciiDigits(s);
        int eq = s.lastIndexOf('=');
        if (eq >= 0) s = s.substring(eq + 1).trim(); // a forex amount: the rupee part
        Boolean debit = null;
        Matcher dc = DR_CR.matcher(s);
        if (dc.find()) {
            String which = dc.group(1) != null ? dc.group(1) : dc.group(2);
            debit = which.equalsIgnoreCase("dr") || which.equals("नामे");
        }
        boolean bracketed = s.contains("(") && s.contains(")");
        // "-₹ 705500.00": the minus is in front of the currency, not the digits.
        boolean leadingMinus = s.startsWith("-") || s.startsWith("−");
        s = s.replace('−', '-');
        Matcher m = NUMBER.matcher(s);
        if (!m.find() || m.end() - m.start() > MAX_NUMBER_CHARS) return null;
        BigDecimal v = parse(m.group());
        if (v == null) return null;
        Matcher times = MULTIPLIER.matcher(s.substring(m.end()));
        if (times.find()) {
            String w = times.group(1).toLowerCase(Locale.ROOT);
            v = v.multiply(w.startsWith("cr") ? new BigDecimal("10000000")
                    : w.startsWith("k") || w.startsWith("t") ? new BigDecimal("1000") : new BigDecimal("100000"));
            v = v.stripTrailingZeros();
            if (v.scale() < 0) v = v.setScale(0, RoundingMode.UNNECESSARY);
        }
        if ((bracketed || leadingMinus) && v.signum() > 0) v = v.negate();
        if (v.abs().compareTo(MAX_AMOUNT) > 0) return null;
        return new Amount(v.setScale(Math.min(Math.max(v.scale(), 0), 4), RoundingMode.HALF_UP), debit);
    }

    /** The first number in the text ("1,25,000.50", " 50.500 kg", "-3", "५०"), or null; also null past MAX_NUMBER_CHARS. */
    public static BigDecimal number(String raw) {
        if (raw == null) return null;
        Matcher m = NUMBER.matcher(asciiDigits(raw));
        if (!m.find() || m.end() - m.start() > MAX_NUMBER_CHARS) return null;
        return parse(m.group());
    }

    private static BigDecimal parse(String number) {
        try {
            BigDecimal v = new BigDecimal(number.replace(",", ""));
            return v.abs().compareTo(MAX_AMOUNT) > 0 ? null : v;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /** The text with every Unicode decimal digit (Devanagari ०-९, Gujarati, Bengali...) as 0-9; null stays null. */
    public static String asciiDigits(String raw) {
        if (raw == null) return null;
        boolean other = false;
        for (int i = 0; i < raw.length() && !other; i++) {
            char c = raw.charAt(i);
            other = c > 127 && Character.isDigit(c);
        }
        if (!other) return raw;
        StringBuilder out = new StringBuilder(raw.length());
        raw.codePoints().forEach(cp -> {
            if (cp > 127 && Character.isDigit(cp)) out.append((char) ('0' + Character.digit(cp, 10)));
            else out.appendCodePoint(cp);
        });
        return out.toString();
    }

    /** The unit a rate is per ("2.00/Nos" → "Nos", "Rs. 45 / Pkt" → "Pkt"); null when it names none ("45.00"). */
    public static String rateUnit(String raw) {
        String s = clean(raw);
        if (s == null) return null;
        int slash = s.indexOf('/');
        String unit = slash < 0 ? null : clean(s.substring(slash + 1));
        return unit == null || unit.equals("-") ? null : unit;
    }

    /** A rate per unit ("2.00/Nos", "Rs. 45 / Pkt"): the number before the slash; null if none or not above 0. */
    public static BigDecimal rate(String raw) {
        String s = clean(raw);
        if (s == null) return null;
        int slash = s.indexOf('/');
        BigDecimal v = number(slash >= 0 ? s.substring(0, slash) : s);
        if (v == null || v.signum() <= 0) return null;
        return v.setScale(Math.min(Math.max(v.scale(), 0), 2), RoundingMode.HALF_UP);
    }

    /** A positive price from an amount cell ("1,250.00", "Rs. 45"), or null. */
    public static BigDecimal price(String raw) {
        Amount a = amount(raw);
        if (a == null || a.value().signum() <= 0) return null;
        return a.value().setScale(2, RoundingMode.HALF_UP);
    }

    /** Text with control characters (Tally's \u0004 markers), zero-width spaces and extra spaces removed; null if empty. */
    /**
     * Munim's words for products that still need an MRP (owner, 13 Nov 2026), the first three
     * named: "Type the MRP for Maggi, Sugar 1kg to save." or "... Maggi, Sugar, Tea and 4 more to save."
     */
    public static String typeTheMrp(java.util.Collection<String> names) {
        List<String> all = new java.util.ArrayList<>(names);
        int shown = Math.min(3, all.size());
        String list = String.join(", ", all.subList(0, shown));
        if (all.size() > shown) list += " and " + (all.size() - shown) + " more";
        return "Type the MRP for " + list + " to save.";
    }

    /** The first three names, then "and N more": "Maggi, Sugar, Tea and 4 more". */
    private static String firstNames(java.util.Collection<String> names) {
        List<String> all = new java.util.ArrayList<>(names);
        int shown = Math.min(3, all.size());
        String list = String.join(", ", all.subList(0, shown));
        if (all.size() > shown) list += " and " + (all.size() - shown) + " more";
        return list;
    }

    /**
     * Munim's words for products an import or a purchase would leave with no selling price (owner,
     * 14 Nov 2026), the first three named: "Type the sale price for Maggi, Sugar 1kg to save."
     */
    public static String typeTheSalePrice(java.util.Collection<String> names) {
        return "Type the sale price for " + firstNames(names) + " to save.";
    }

    /** "The sale price is above the MRP for Maggi, Cerelac. Check them." (owner, 14 Nov 2026). */
    public static String salePriceAboveMrp(java.util.Collection<String> names) {
        return "The sale price is above the MRP for " + firstNames(names) + ". Check them.";
    }

    /** "The cost price is above the MRP for Maggi, Cerelac. Check them." (owner, 14 Nov 2026). */
    public static String costPriceAboveMrp(java.util.Collection<String> names) {
        return "The cost price is above the MRP for " + firstNames(names) + ". Check them.";
    }

    /**
     * The most a sale or cost price may be (owner, 14 Nov 2026): the MRP per piece, times the pieces in
     * one billed unit when a line is in cases (pack ≥ 2). Null when the MRP isn't known.
     */
    public static BigDecimal priceLimit(BigDecimal mrp, BigDecimal pack) {
        if (mrp == null || mrp.signum() <= 0) return null;
        if (pack != null && pack.compareTo(BigDecimal.valueOf(2)) >= 0) return mrp.multiply(pack.setScale(0, RoundingMode.DOWN));
        return mrp;
    }

    /** A positive price above the limit (none when the limit isn't known). */
    public static boolean above(BigDecimal price, BigDecimal limit) {
        return limit != null && price != null && price.signum() > 0 && price.compareTo(limit) > 0;
    }

    public static String clean(String raw) {
        if (raw == null) return null;
        String s = CONTROL.matcher(raw).replaceAll(" ");
        s = s.replace(' ', ' ').replaceAll("\\s+", " ").trim();
        return s.isEmpty() ? null : s;
    }

    /** {@link #clean} for a Tally system value: "Not Applicable", "Primary", "Any" mean none. */
    public static String cleanTally(String raw) {
        String s = clean(raw);
        if (s == null) return null;
        String l = s.toLowerCase(Locale.ROOT);
        return l.equals("not applicable") || l.equals("primary") || l.equals("any") || l.equals("end of list") ? null : s;
    }

    /** At most {@code max} characters. */
    public static String fit(String s, int max) {
        if (s == null || s.length() <= max) return s;
        return s.substring(0, max).trim();
    }

    /**
     * An Indian mobile number as Munim stores it: 10 digits starting 6–9. "+91 98765 43210",
     * "098765-43210", "9876543210" and "९८७६५४३२१०" all give "9876543210". Null for anything else.
     */
    public static String mobile(String raw) {
        if (raw == null) return null;
        raw = asciiDigits(raw);
        // A landline written with its STD code ("0731-2345678", "0120 2345678"): its digits can
        // look like 0 + a mobile number, but the split gives it away (a mobile's halves are 5 + 5).
        if (raw.trim().matches("0\\d{2,4}[-\\s/]+\\d{6,8}")) return null;
        String digits = raw.replaceAll("\\D", "");
        if (digits.length() == 12 && digits.startsWith("91")) digits = digits.substring(2);
        else if (digits.length() == 11 && digits.startsWith("0")) digits = digits.substring(1);
        return digits.length() == 10 && digits.charAt(0) >= '6' ? digits : null;
    }

    /**
     * The first mobile in a cell that may hold two ("98765 43210 / 99887 76655", "9876543210, 9988776655"),
     * or null. A cell with letters other than "+91", "mob", "ph" around the number isn't one.
     */
    public static String mobileIn(String raw) {
        String s = clean(asciiDigits(raw));
        if (s == null || s.length() > 60) return null;
        String one = mobile(s);
        if (one != null && s.replaceAll("(?i)mob(?:ile)?|ph(?:one)?|tel|[\\d\\s+\\-().:/]", "").isEmpty()) return one;
        for (String part : s.split("[,;/|]|\\s{2,}")) {
            String m = mobile(part);
            if (m != null && part.replaceAll("(?i)mob(?:ile)?|ph(?:one)?|tel|[\\d\\s+\\-().:]", "").isEmpty()) return m;
        }
        return null;
    }

    /** A GSTIN with a good checksum, in capitals and without spaces ("27aapfu0939f1zv" → "27AAPFU0939F1ZV"); null otherwise. */
    public static String gstin(String raw) {
        String s = clean(raw);
        if (s == null || s.length() > 20) return null;
        s = s.replaceAll("[\\s\\-]", "").toUpperCase(Locale.ROOT);
        if (!GSTIN.matcher(s).matches()) return null;
        return s.charAt(14) == gstinCheck(s) ? s : null;
    }

    /** The checksum character of a GSTIN's first 14 characters (GSTN's mod-36 rule). */
    public static char gstinCheck(String first14) {
        String chars = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZ";
        int sum = 0;
        for (int i = 0; i < 14; i++) {
            int v = chars.indexOf(first14.charAt(i));
            int p = v * (i % 2 == 0 ? 1 : 2);
            sum += p / 36 + p % 36;
        }
        return chars.charAt((36 - sum % 36) % 36);
    }

    /** A PIN code: 6 digits, the first 1-9 ("302001", "302 001", "३०२००१"); null otherwise. */
    public static String pin(String raw) {
        String s = clean(asciiDigits(raw));
        if (s == null || !PIN.matcher(s).matches()) return null;
        return s.replace(" ", "");
    }

    /** An HSN/SAC code: 4, 6 or 8 digits ("1905", "1905 31 00"); null otherwise. */
    public static String hsn(String raw) {
        String s = clean(asciiDigits(raw));
        if (s == null || s.length() > 12) return null;
        s = s.replace(" ", "").replace(".", "");
        return HSN.matcher(s).matches() ? s : null;
    }

    /** A serial number ("1", "12.", "3)"), or null. */
    public static Integer serial(String raw) {
        String s = clean(asciiDigits(raw));
        if (s == null) return null;
        Matcher m = SERIAL.matcher(s);
        return m.matches() ? Integer.valueOf(m.group(1)) : null;
    }

    /** A percentage: "5%", "12.5 %", or a bare number from 0 to 100 ("18"); null otherwise. */
    public static BigDecimal percent(String raw) {
        String s = clean(asciiDigits(raw));
        if (s == null || s.length() > 12) return null;
        Matcher m = PERCENT.matcher(s);
        if (m.matches()) return new BigDecimal(m.group(1));
        if (!PLAIN.matcher(s).matches()) return null;
        BigDecimal v = new BigDecimal(s);
        return v.signum() >= 0 && v.compareTo(BigDecimal.valueOf(100)) <= 0 ? v : null;
    }

    /** Whether a cell says it is a percentage ("5%"), not just a small number. */
    public static boolean hasPercentSign(String raw) {
        String s = clean(raw);
        return s != null && s.length() <= 12 && PERCENT.matcher(asciiDigits(s)).matches();
    }

    /**
     * Whether a cell is written as money: a number with Indian or Western grouping, ₹/Rs, decimals,
     * "lakh"/"k", "/-", brackets or Dr/Cr, and nothing else (a unit, a date, a mobile written bare).
     */
    public static boolean isMoney(String raw) {
        String s = clean(raw);
        if (s == null || s.length() > MAX_NUMBER_CHARS) return false;
        s = asciiDigits(s);
        if (!MONEY.matcher(s).matches()) return false;
        // A bare 10-digit mobile isn't an amount.
        return !(s.matches("\\+?\\d{10,13}") && mobile(s) != null);
    }

    /** Whether a money cell shows it is money, not a count: decimals, grouping, a currency, Dr/Cr, lakh. */
    public static boolean looksLikeMoney(String raw) {
        String s = clean(raw);
        return s != null && s.length() <= MAX_NUMBER_CHARS && isMoney(s) && MONEY_MARK.matcher(asciiDigits(s)).find();
    }

    /**
     * A quantity, with the unit written after it when it is one traders use: "60 PC", "12 Nos",
     * "2.5 kg", "5 bori", "1,200", "६० पीस". Null for anything else ("60 Parle", "₹ 60").
     */
    public static Quantity quantity(String raw) {
        String s = clean(raw);
        if (s == null || s.length() > 30) return null;
        Matcher m = QTY.matcher(asciiDigits(s));
        if (!m.matches()) return null;
        BigDecimal v = parse(m.group(1));
        if (v == null || v.abs().compareTo(MAX_QUANTITY) > 0) return null;
        String unit = m.group(2);
        if (unit != null) {
            if (!isUnit(unit)) return null;
            unit = unit.replace(".", "");
        }
        return new Quantity(v, unit);
    }

    /** Whether a word is a unit traders count goods in ("PC", "Nos.", "kg", "bori", "बोरी"). */
    public static boolean isUnit(String raw) {
        String s = clean(raw);
        if (s == null || s.length() > 12) return false;
        return UNITS.contains(Normalizer.normalize(s, Normalizer.Form.NFC).toLowerCase(Locale.ROOT).replace(".", ""));
    }

    /** Dr (true), Cr (false) or neither (null), for a cell that is only that ("Dr", "Cr.", "Debit", "नामे", "जमा"). */
    public static Boolean drCr(String raw) {
        String s = clean(raw);
        if (s == null || s.length() > 8) return null;
        s = Normalizer.normalize(s, Normalizer.Form.NFC).toLowerCase(Locale.ROOT).replace(".", "");
        if (DEBIT.contains(s)) return true;
        if (CREDIT.contains(s)) return false;
        return null;
    }

    /** A paid marker read: true for paid ("Paid", "✓", "जमा", "Yes"), false for not ("Unpaid", "बाकी", "No"), null otherwise. */
    public static Boolean flag(String raw) {
        String s = clean(raw);
        if (s == null || s.length() > 10) return null;
        s = Normalizer.normalize(s, Normalizer.Form.NFC).toLowerCase(Locale.ROOT).replace(".", "");
        if (YES.contains(s)) return true;
        if (NO.contains(s)) return false;
        return null;
    }

    /**
     * A date as Indian files write it, day first: "31/03/24", "31-03-2024", "31.3.2024",
     * "31-Mar-2024", "31 March 2024", "2024-03-31", "Mar 31, 2024". Null for anything else; for an
     * Excel serial use {@link #excelDate}.
     */
    public static LocalDate date(String raw) {
        String s = clean(asciiDigits(raw));
        if (s == null || s.length() > 24) return null;
        try {
            Matcher m = DMY.matcher(s);
            if (m.matches()) return LocalDate.of(year(m.group(3)), Integer.parseInt(m.group(2)), Integer.parseInt(m.group(1)));
            m = YMD.matcher(s);
            if (m.matches()) return LocalDate.of(Integer.parseInt(m.group(1)), Integer.parseInt(m.group(2)), Integer.parseInt(m.group(3)));
            m = D_MON_Y.matcher(s);
            if (m.matches()) {
                Integer month = month(m.group(2));
                return month == null ? null : LocalDate.of(year(m.group(3)), month, Integer.parseInt(m.group(1)));
            }
            m = MON_D_Y.matcher(s);
            if (m.matches()) {
                Integer month = month(m.group(1));
                return month == null ? null : LocalDate.of(Integer.parseInt(m.group(3)), month, Integer.parseInt(m.group(2)));
            }
        } catch (DateTimeException | NumberFormatException e) {
            return null;
        }
        return null;
    }

    /** An Excel date serial (days since 30 Dec 1899) between 1955 and 2119 ("45383" = 2024-04-01); null otherwise. */
    public static LocalDate excelDate(String raw) {
        String s = clean(raw);
        if (s == null || !s.matches("\\d{5}(?:\\.0+)?")) return null;
        int days = Integer.parseInt(s.substring(0, 5));
        return days >= 20000 && days <= 80000 ? LocalDate.of(1899, 12, 30).plusDays(days) : null;
    }

    private static int year(String y) {
        int v = Integer.parseInt(y);
        return y.length() == 2 ? 2000 + v : v;
    }

    private static Integer month(String name) {
        String n = name.toLowerCase(Locale.ROOT);
        if (n.length() > 4 && !n.equals("sept")) n = n.substring(0, 3);
        return MONTHS.get(n);
    }

    /**
     * Whether a cell reads like a name (of an item, a party, a city): at least 2 letters of any
     * script, letters most of what is written, and not a date, a GSTIN, a unit, Dr/Cr or a
     * paid marker.
     */
    public static boolean nameLike(String raw) {
        String s = clean(raw);
        if (s == null || s.length() > MAX_CELL) return false;
        int letters = 0, other = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (Character.isLetter(c) || Character.getType(c) == Character.NON_SPACING_MARK
                    || Character.getType(c) == Character.COMBINING_SPACING_MARK) letters++;
            else if (!Character.isWhitespace(c)) other++;
        }
        if (letters < 2 || letters < other) return false;
        return date(s) == null && gstin(s) == null && !isUnit(s) && drCr(s) == null && flag(s) == null;
    }

    /**
     * A compound unit as Tally names it, "Box of 12 Nos": goods counted in {@code main} (Box), each
     * holding {@code per} loose {@code sub} (12 Nos). Munim keeps such an item in one of the two,
     * the unit Tally writes its stock in, and bills it in that unit, with no conversion between
     * them (29 and 30 Oct 2026).
     */
    public record Compound(String main, BigDecimal per, String sub) {
        /** Which of the two units {@code text} names ("box" or "Box of 12 Nos" → main, "Nos" → sub), as spelt here; null for neither. */
        public String named(String text) {
            if (text == null) return null;
            String t = text.trim();
            if (t.equalsIgnoreCase(main)) return main;
            if (t.equalsIgnoreCase(sub)) return sub;
            Compound c = compound(t);
            return c != null && c.main().equalsIgnoreCase(main) && c.sub().equalsIgnoreCase(sub) ? main : null;
        }
    }

    /** The compound unit "Box of 12 Nos" read, or null for a simple unit ("Bag", "kg") or none. */
    public static Compound compound(String unit) {
        if (unit == null) return null;
        Matcher m = COMPOUND.matcher(unit.trim());
        if (!m.matches() || m.group(2).length() > MAX_NUMBER_CHARS) return null;
        return new Compound(m.group(1).trim(), new BigDecimal(m.group(2)), m.group(3).trim());
    }

    /** A name as compared for duplicates: case, spacing and Unicode form don't matter. */
    public static String key(String name) {
        if (name == null) return "";
        String s = Normalizer.normalize(name, Normalizer.Form.NFC);
        return s.toLowerCase(Locale.ROOT).replaceAll("\\s+", " ").trim();
    }
}
