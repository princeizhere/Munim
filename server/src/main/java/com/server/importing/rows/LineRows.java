package com.server.importing.rows;

import com.server.importing.DocumentHeader;
import com.server.importing.ImportRow;
import com.server.importing.ImportTarget;
import com.server.importing.InterpretedRows;
import com.server.util.Quantities;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A purchase invoice's or a sale bill's lines (PURCHASE_LINES, SALE_LINES): the invoice-line check
 * of {@code PdfParserService.invoiceLine}, for every reader.
 * <ul>
 *   <li>qty × rate × (1 − disc%) must be the amount, within ₹1 or 1%; a line that isn't is CHECK
 *       with both numbers in its note, never quietly changed, unless the amount is a whole N ≥ 2
 *       times it: then the qty is billed units (CS) of N pieces at the rate per piece
 *       ({@code values.pack} = N, cost = amount ÷ qty; the Shree Marketing bill, 14 Nov 2026);</li>
 *   <li>a purchase line's cost ({@code values.cost_price}, per unit, computed: PURCHASE_LINES has no
 *       such column) is amount ÷ qty when there's a discount or no rate, else the rate (ELBOW 110MM,
 *       60 PC at 105.00 less 50% = 3,150.00: cost 52.50);</li>
 *   <li>a sale line's unit price is amount ÷ qty when only the amount is printed;</li>
 *   <li>"60 PC" in the qty cell is 60 and the unit PC; no qty is 1 (CHECK); a qty that can't be read,
 *       or is 0 or less, is UNREAD (a return or a misread is never bought or sold);</li>
 *   <li>the lines' sum is checked against the total in the table (a Total row) or the titles, with
 *       the tax, charge, discount and round-off rows taken into account for a grand total;</li>
 *   <li>the header (supplier, invoice number, date, total) comes from the titles, or from a column
 *       mapped to it.</li>
 * </ul>
 */
@Component
public class LineRows extends TableRows {

    private static final BigDecimal HUNDRED = new BigDecimal("100");
    /** The cells no field reads (TableRows, a purchase file's text), joined. */
    static final String REST = "_rest";
    /** "[30 PC] 1,222.00 [PC] [60.40 %]": a qty, the rate and its discount run together in one cell. */
    private static final java.util.regex.Pattern RUN_TOGETHER = java.util.regex.Pattern.compile(
            "(?:(\\d+(?:\\.\\d+)?)\\s*([A-Za-z]{1,6})\\s+)?(\\d[\\d,]*(?:\\.\\d{1,2})?)(?:\\s+[A-Za-z]{1,6}\\.?)?(?:\\s+(\\d{1,2}(?:\\.\\d{1,2})?)\\s*%)?");

    /** A word of a name: its letters and digits ("18(1+2X22.5g)" is 18, 1, 2X22, 5g). */
    private static final Pattern WORD = Pattern.compile("[\\p{L}\\p{N}]+");
    /** A stage written after its word: "PRO1", "STG2", "STAGE3" (2 letters or more, then 1 or 2 digits). */
    private static final Pattern STAGE = Pattern.compile("(\\p{L}{2,})(\\d{1,2})");
    /** The words a stage number follows on its own ("PRO 3", "STAGE 2", "NO 1"). */
    private static final Set<String> STAGE_WORDS = Set.of("pro", "stg", "stage", "step", "no", "number", "plus");
    /** Pack, price and print words: never a stage's word ("Rs2 Off"). */
    private static final Set<String> PRINT_WORDS = Set.of("bib", "box", "jar", "tin", "pch", "pkt", "pack", "pouch", "btl",
            "bottle", "can", "ws", "nr", "in", "pr", "off", "rs", "new", "free", "mrp", "pc", "pcs", "cs", "case", "festive");

    /**
     * The read's short names made final (owner, 15 Nov 2026: "KIT KAT 2F 24F 18(1+2X22.5g) Festive IN",
     * MRP 50, is the product "Kit Kat"), as {@code values.short_name}; {@code values.name} stays the
     * bill's full name. A suggestion (by table row) is kept only when every word of it is a word of
     * the line's own name, case aside ("Kitkat" or "Choco" not on the line: none, the full name is
     * kept); its stage number is kept ("LACTOGEN PRO1": "Lactogen Pro 1", owner 15 Nov 2026), any
     * other number (a size, a count, a price) is left out ({@link #sayWords}). The same short name at
     * the same MRP is one product: nothing is added to tell such lines apart, they're joined.
     */
    public static List<ImportRow> shortNames(List<ImportRow> rows, Map<Integer, String> suggested) {
        if (suggested == null || suggested.isEmpty()) return rows;
        Map<Integer, List<String>> words = new HashMap<>();   // a row's short name, word by word
        for (int i = 0; i < rows.size(); i++) {
            ImportRow r = rows.get(i);
            Object name = r.values().get("name");
            String suggestion = suggested.get(r.row());
            if (!(name instanceof String n) || suggestion == null) continue;
            List<String> own = sayWords(n, true);
            Set<String> ownKeys = new java.util.HashSet<>();
            for (String w : own) ownKeys.add(w.toLowerCase(java.util.Locale.ROOT));
            List<String> kept = new ArrayList<>();
            boolean madeUp = false;
            // The suggestion's numbers, all of them, kept only when the line has them as a stage.
            for (String w : sayWords(suggestion, false)) {
                boolean number = isNumber(w);
                if (!ownKeys.contains(w.toLowerCase(java.util.Locale.ROOT))) {
                    if (number) continue; // a size, count or price the line has only as such
                    madeUp = true;
                    break;
                }
                kept.add(number ? w : titleCase(w));
            }
            if (madeUp || kept.stream().noneMatch(w -> !isNumber(w))) continue;
            words.put(i, kept);
        }
        // The same short name at the same MRP is the same product, its lines joined (owner, 15 Nov
        // 2026: "Kit Kat" at 50 is one product, never "Kit Kat 4" or "Kit Kat In").
        List<ImportRow> out = new ArrayList<>(rows.size());
        for (int i = 0; i < rows.size(); i++) {
            ImportRow r = rows.get(i);
            List<String> w = words.get(i);
            if (w == null) {
                out.add(r);
                continue;
            }
            Map<String, Object> values = new java.util.LinkedHashMap<>(r.values());
            values.put("short_name", RowValues.fit(String.join(" ", w), 200));
            out.add(new ImportRow(r.row(), r.page(), r.status(), values, r.raw(), r.notes(), r.match()));
        }
        return out;
    }

    /**
     * A name's words as a shopkeeper says them (owner, 15 Nov 2026: "Lactogen 1 number, Cerelac 2
     * number"): its words of letters (a hyphen's parts apart: "Masala-ae-Magic") and its stage
     * numbers, 1 or 2 digits on their own ("PRO 3") or after a word ("PRO1", "STG1": "PRO", "1").
     * Never a size, count, price or code: "24x400g", "2F", "18(1+2X22.5g)", "INLEB086", "N6", "Rs2".
     */
    static List<String> sayWords(String s, boolean stagesOnly) {
        List<String> out = new ArrayList<>();
        if (s == null) return out;
        String before = null;
        for (String token : s.trim().split("\\s+")) {
            String t = token.replaceAll("^[^\\p{L}\\p{N}]+|[^\\p{L}\\p{N}]+$", "");
            String after = before;
            before = t.toLowerCase(java.util.Locale.ROOT);
            if (t.isEmpty()) continue;
            if (t.matches("\\d{1,2}")) {
                // "PRO 3" is a stage; "KIT KAT 4 Finger" a count (4 fingers), left out.
                if (!stagesOnly || (after != null && STAGE_WORDS.contains(after))) out.add(t);
                continue;
            }
            Matcher stage = STAGE.matcher(t);
            if (stage.matches()) {
                out.add(stage.group(1));
                if (!PRINT_WORDS.contains(stage.group(1).toLowerCase(java.util.Locale.ROOT))) out.add(stage.group(2));
                continue;
            }
            for (String w : words(t)) if (w.chars().allMatch(Character::isLetter)) out.add(w);
        }
        return out;
    }

    private static boolean isNumber(String w) {
        return !w.isEmpty() && w.chars().allMatch(Character::isDigit);
    }

    private static List<String> words(String s) {
        List<String> out = new ArrayList<>();
        Matcher m = WORD.matcher(s == null ? "" : s);
        while (m.find()) out.add(m.group());
        return out;
    }

    private static String titleCase(String w) {
        if (w.isEmpty()) return w;
        return w.substring(0, 1).toUpperCase(java.util.Locale.ROOT) + w.substring(1).toLowerCase(java.util.Locale.ROOT);
    }

    private static String mrpKey(Object mrp) {
        if (mrp instanceof BigDecimal b) return b.stripTrailingZeros().toPlainString();
        return mrp == null ? "" : mrp.toString().trim();
    }

    @Override
    public Set<ImportTarget> targets() {
        return EnumSet.of(ImportTarget.PURCHASE_LINES, ImportTarget.SALE_LINES);
    }

    @Override
    void read(Context ctx, int row, Map<String, String> texts, String lineText, Read read) {
        boolean purchase = ctx.target == ImportTarget.PURCHASE_LINES;
        if (purchase) runTogether(texts);
        String name = name(texts.get("name"), 200, ctx, read);
        if (name != null) read.values.put("name", name);

        // Quantity, and a unit written with it.
        BigDecimal qty;
        String unitFromQty = null;
        String qtyText = texts.get("qty");
        if (qtyText == null) {
            qty = BigDecimal.ONE;
            read.check("No quantity: taken as 1.");
        } else {
            RowValues.Qty q = RowValues.quantity(qtyText);
            if (q == null) {
                read.unread("The quantity '" + RowValues.fit(qtyText, 40) + "' couldn't be read.");
                qty = null;
            } else {
                qty = q.value();
                unitFromQty = q.unit();
                if (qty.signum() <= 0) {
                    read.unread("The quantity is " + Quantities.format(qty) + ": it must be more than 0.");
                    qty = null;
                } else if (qty.compareTo(RowValues.MAX_LINE_QTY) > 0) {
                    read.unread("The quantity " + qty.toPlainString() + " is too large.");
                    qty = null;
                } else if (Quantities.decimals(qty) > Quantities.MAX_SCALE) {
                    BigDecimal kept = qty.setScale(Quantities.MAX_SCALE, RoundingMode.HALF_UP);
                    read.check("The quantity " + qty.toPlainString() + " is rounded to " + Quantities.format(kept) + ".");
                    qty = kept;
                }
            }
        }
        if (qty != null) read.values.put("qty", Quantities.plain(qty));

        String unit = RowValues.unit(texts.get("unit"));
        if (unit == null && texts.get("unit") != null) {
            unit = RowValues.fit(texts.get("unit").toUpperCase(java.util.Locale.ROOT), 20);
        }
        if (unit == null) unit = unitFromQty != null ? unitFromQty : ctx.unitHint;
        // "EA" (each) on a bill is a piece (owner, 15 Nov 2026: cases are counted in pieces too).
        if ("EA".equals(unit) || "EACH".equals(unit)) unit = com.server.util.Units.DEFAULT;
        if (unit != null) read.values.put("unit", unit);

        String priceKey = purchase ? "rate" : "unit_price";
        BigDecimal rate = money(texts.get(priceKey), purchase ? "rate" : "unit price", RowValues.MAX_LINE, read);
        if (rate != null && rate.signum() < 0) {
            read.unread("The " + (purchase ? "rate" : "unit price") + " is below 0.");
            rate = null;
        }
        if (rate != null && rate.signum() == 0) rate = null; // 0 is no price
        BigDecimal amount = money(texts.get("amount"), "amount", RowValues.MAX_LINE, read);
        if (amount != null && amount.signum() < 0) {
            read.unread("The amount is below 0.");
            amount = null;
        }
        if (amount != null && amount.signum() == 0) amount = null;

        BigDecimal discount = null;
        BigDecimal discountRupees = null;
        String discText = purchase ? texts.get("discount_percent") : null;
        if (discText != null) {
            discount = RowValues.percent(discText);
            if (discount == null) {
                RowValues.Amount flat = discText.contains("%") ? null : RowValues.amount(discText);
                if (flat != null && flat.value().signum() >= 0) discountRupees = RowValues.rupees(flat.value());
                else read.unread("The discount '" + RowValues.fit(discText, 20) + "' couldn't be read.");
            }
        }
        if (rate != null) read.values.put(priceKey, rate);
        if (discount != null && discount.signum() > 0) read.values.put("discount_percent", discount);
        if (amount != null) read.values.put("amount", amount);
        if (qty == null) return;

        if (purchase) {
            cost(qty, rate, discount, discountRupees, amount, name, unit,
                    RowValues.amount(texts.get(PIECES_READ)) == null ? null : RowValues.amount(texts.get(PIECES_READ)).value(),
                    RowValues.amount(texts.get(LOOSE_READ)) == null ? null : RowValues.amount(texts.get(LOOSE_READ)).value(),
                    texts.get("mrp"), read);
            mrp(texts.get("mrp"), name, rate, discount, discountRupees, read);
        } else unitPrice(qty, rate, amount, read);
    }

    /**
     * A purchase PDF whose Rate column came out empty, with the rate, unit and discount run together
     * in a cell no field reads ("105.00 PC 50 %", and "30 PC 1,222.00 PC 60.40 %" with the qty too:
     * the DDS bill). Taken only when qty × rate less the discount is the line's amount.
     */
    private static void runTogether(Map<String, String> texts) {
        String rest = texts.get(REST);
        if (rest == null || texts.get("rate") != null || texts.get("amount") == null) return;
        java.util.regex.Matcher m = RUN_TOGETHER.matcher(rest.strip());
        if (!m.matches()) return;
        RowValues.Amount amount = RowValues.amount(texts.get("amount"));
        RowValues.Amount rate = RowValues.amount(m.group(3));
        RowValues.Qty given = texts.get("qty") != null ? RowValues.quantity(texts.get("qty")) : null;
        BigDecimal qty = given != null ? given.value() : m.group(1) != null ? new BigDecimal(m.group(1)) : null;
        if (amount == null || rate == null || qty == null || rate.value().signum() <= 0) return;
        BigDecimal disc = m.group(4) != null ? new BigDecimal(m.group(4)) : BigDecimal.ZERO;
        if (disc.compareTo(HUNDRED) >= 0) return;
        BigDecimal net = rate.value().multiply(HUNDRED.subtract(disc)).divide(HUNDRED, 6, RoundingMode.HALF_UP);
        if (!near(net.multiply(qty), amount.value())) return;
        texts.put("rate", m.group(3));
        if (disc.signum() > 0 && texts.get("discount_percent") == null) texts.put("discount_percent", m.group(4) + "%");
        if (given == null) texts.put("qty", m.group(1) + " " + m.group(2));
    }

    /**
     * A price printed with the item's name: "MRP 20", "(MRP-20)", "Rs 10", "Rs.2", "₹14", "5/-". Never
     * a size or count (1kg, 110MM, No.1, Box of 12), and never "@140" (on a bill "@" is the rate).
     */
    private static final Pattern PRICE_IN_NAME = Pattern.compile(
            "(?i)(?:\\bm\\.?r\\.?p\\.?\\s*[-:.]?\\s*(?:rs\\.?|₹)?\\s*|(?:\\brs\\.?|₹)\\s*)(\\d{1,6}(?:\\.\\d{1,2})?)(?!\\d)(?!\\.\\d)"
                    + "|(?<![\\d.])(\\d{1,6}(?:\\.\\d{1,2})?)\\s*/-");

    /**
     * A purchase line's MRP ({@code values.mrp}), saved on its product: only the MRP printed on the
     * bill. Never guessed from the rate, with a discount or without (owner, 12 Nov 2026: "it should
     * never guess"; the MRP is what's printed on the packet). Where it's printed:
     * <ul>
     *   <li>an MRP column (MRP, M.R.P., Retail Price, List Price, Printed Price). On a text PDF an
     *       empty MRP cell can come back as the rate beside it: an MRP equal to the rate on a line
     *       with no discount, or at or below the line's cost per unit, is dropped (the shop never
     *       pays the full MRP), so it's left empty;</li>
     *   <li>else a price written with the item's name ("5 Star 5/-", "Maggi ₹14", "Lays (MRP-20)"),
     *       read here rather than by the AI (13 Nov 2026: both providers missed it; the name keeps
     *       it). Two different prices in the name: none.</li>
     * </ul>
     */
    private static void mrp(String mrpText, String name, BigDecimal rate, BigDecimal discount, BigDecimal discountRupees,
                            Read read) {
        BigDecimal mrp = null;
        if (mrpText != null) {
            RowValues.Amount a = RowValues.amount(mrpText);
            if (a != null && a.value().signum() > 0) mrp = a.value();
            boolean discounted = (discount != null && discount.signum() > 0) || (discountRupees != null && discountRupees.signum() > 0);
            if (mrp != null && rate != null && !discounted && mrp.compareTo(rate) == 0) mrp = null;
            // A shop never buys at or above the MRP: an MRP column's value at or below what one unit cost
            // is the rate read into the wrong column (13 Nov 2026: Sarvam's PDF reads), so none. With a
            // pack (2 CS of 24), the MRP is a piece's: compared with a piece's cost (cost ÷ pack).
            if (mrp != null && read.values.get("cost_price") instanceof BigDecimal cost && mrp.compareTo(cost) <= 0) mrp = null;
        }
        if (mrp == null) mrp = priceInName(name);
        if (mrp == null || mrp.compareTo(RowValues.MAX_LINE) > 0) return;
        read.values.put("mrp", RowValues.rupees(mrp));
    }

    /** The one price written with a name ("5 Star 5/-": 5), or null when there's none or two different ones. */
    static BigDecimal priceInName(String name) {
        if (name == null || name.isBlank()) return null;
        BigDecimal found = null;
        Matcher m = PRICE_IN_NAME.matcher(RowValues.asciiDigits(name));
        while (m.find()) {
            String n = m.group(1) != null ? m.group(1) : m.group(2);
            BigDecimal v = new BigDecimal(n);
            if (v.signum() <= 0) continue;
            if (found != null && found.compareTo(v) != 0) return null;
            found = v;
        }
        return found;
    }

    /** A purchase line's cost per unit, and the qty × rate check. */
    private static void cost(BigDecimal qty, BigDecimal rate, BigDecimal discount, BigDecimal discountRupees,
                             BigDecimal amount, String name, String unit, BigDecimal piecesRead, BigDecimal loose,
                             String mrpText, Read read) {
        if (loose != null && loose.signum() > 0 && (unit == null || !PIECE_UNITS.contains(unit))) {
            casesAndLoose(qty, loose, rate, discount, amount, name, unit, piecesRead, read);
            return;
        }
        boolean discounted = (discount != null && discount.signum() > 0) || (discountRupees != null && discountRupees.signum() > 0);
        BigDecimal cost;
        if (rate != null && amount != null) {
            BigDecimal net = discount == null ? rate : rate.multiply(HUNDRED.subtract(discount)).divide(HUNDRED, 6, RoundingMode.HALF_UP);
            BigDecimal expected = net.multiply(qty);
            BigDecimal flat = discount == null && discountRupees != null ? discountRupees : BigDecimal.ZERO;
            if (discount == null && discountRupees != null) expected = expected.subtract(discountRupees);
            // The rate is a piece's and the qty cases (2 CS × 576 × 8.54 = the amount): the pieces in a case.
            Integer pack = near(expected, amount) ? null : piecePack(qty, net, flat, amount, name, piecesRead);
            // A Gross Amt before the line's discount: the plain rate's whole multiple.
            if (pack == null && discounted && !near(expected, amount)) pack = pack(qty, rate, BigDecimal.ZERO, amount, name);
            // The rate is the billed unit's (250 CART × 649.75 = the amount) and the bill says the pieces in one.
            if (pack == null) pack = unitPack(qty, amount, unit, name, piecesRead, mrpText);
            if (pack != null) {
                inPieces(qty, pack, unit, amount, name, null, read);
                return;
            }
            if (!near(expected, amount)) {
                read.check(Quantities.format(qty) + " × " + rupees(rate)
                        + (discount != null && discount.signum() > 0 ? " less " + discount.stripTrailingZeros().toPlainString() + "%" : "")
                        + (discountRupees != null && discount == null ? " less " + rupees(discountRupees) : "")
                        + " = " + rupees(expected) + ", but the amount is " + rupees(amount) + ".");
            } else if (discountRupees != null && discount == null && discountRupees.signum() > 0) {
                read.note("The discount is read as " + rupees(discountRupees) + " off the line.");
            }
            cost = discounted || !near(expected, amount) ? amount.divide(qty, 2, RoundingMode.HALF_UP) : rate;
            if (discounted) read.note("Cost = amount ÷ qty.");
        } else if (amount != null) {
            Integer pack = unitPack(qty, amount, unit, name, piecesRead, mrpText);
            if (pack != null) {
                inPieces(qty, pack, unit, amount, name, null, read);
                return;
            }
            cost = amount.divide(qty, 2, RoundingMode.HALF_UP);
            read.note("Cost = amount ÷ qty.");
        } else if (rate != null) {
            if (discount != null && discount.signum() > 0) {
                cost = rate.multiply(HUNDRED.subtract(discount)).divide(HUNDRED, 2, RoundingMode.HALF_UP);
                read.note("Cost = rate less " + discount.stripTrailingZeros().toPlainString() + "%.");
            } else if (discountRupees != null && discountRupees.signum() > 0) {
                cost = rate.subtract(discountRupees.divide(qty, 2, RoundingMode.HALF_UP));
                read.check("Cost = rate less the discount shared over the qty.");
            } else {
                cost = rate;
            }
        } else {
            read.check("No rate or amount: add the cost.");
            return;
        }
        if (cost.signum() <= 0 || cost.compareTo(RowValues.MAX_LINE) > 0) {
            read.unread("The cost " + rupees(cost) + " can't be right.");
            return;
        }
        read.values.put("cost_price", RowValues.rupees(cost));
    }

    /** The AI's read of the loose pieces bought on a line besides its cases ("2 CS + 5 EA": 5), a cell. */
    public static final String LOOSE_READ = "loose_pieces";
    /**
     * {@code values.loose}: of the line's pieces ({@code qty}), how many were bought loose, not in its
     * cases (owner, 22 Nov 2026: "piece in one line and box in one line, as the company's bill prints
     * it"). The review shows them as a line of their own.
     */
    public static final String LOOSE = "loose";

    /** {@code values.pack}: no longer given (a line is in pieces since 15 Nov 2026); kept for older readers. */
    public static final String PACK = "pack";
    /** The AI's read of the pieces in one billed unit ("Bag 1, Qty 600": 600; "X 180 CAKES": 180), a cell. */
    public static final String PIECES_READ = "pieces_per_unit";
    /** {@code values.case_size} and {@code case_unit}: a line bought in a big unit, its pieces in one (180) and the unit (CART). */
    public static final String CASE_SIZE = "case_size";
    public static final String CASE_UNIT = "case_unit";
    /** Units that are a piece or a measure, never a case of pieces. */
    private static final Set<String> PIECE_UNITS = Set.of("PC", "PCS", "PIECE", "PIECES", "NOS", "NO", "NUMBER", "NAG", "EA",
            "EACH", "KG", "KGS", "G", "GM", "GMS", "GRAM", "GRAMS", "L", "LT", "LTR", "LTRS", "LITRE", "LITRES", "ML", "MTR", "M", "FT");

    /**
     * A line bought in a big unit as pieces (owner, 15 Nov 2026: stock, MRP and prices are a piece's):
     * 2 CS of 576 are 1,152 pieces, each costing the amount ÷ 1,152; the big unit and its pieces are
     * kept on the line ({@link #CASE_UNIT}, {@link #CASE_SIZE}) for the product to remember.
     */
    private static void inPieces(BigDecimal qty, int pack, String unit, BigDecimal amount, String name, BigDecimal loose,
                                 Read read) {
        BigDecimal inCases = qty.multiply(BigDecimal.valueOf(pack));
        BigDecimal pieces = loose != null && loose.signum() > 0 ? inCases.add(loose) : inCases;
        if (pieces.compareTo(RowValues.MAX_LINE_QTY) > 0) {
            read.unread("The quantity " + Quantities.format(pieces) + " pieces is too large.");
            return;
        }
        String big = unit == null || PIECE_UNITS.contains(unit) ? "CASE" : RowValues.fit(unit, 20);
        read.values.put("qty", Quantities.plain(pieces));
        read.values.put("unit", com.server.util.Units.DEFAULT);
        // A case of boxes ("24(24x17.4g)": 24 boxes of 24) is counted in boxes, the unit a shop sells it
        // by; a case of pieces ("24x300g", "X 180 CAKES") in cases (owner, 15 Nov 2026).
        Integer box = boxSize(name, pack);
        read.values.put(CASE_SIZE, BigDecimal.valueOf(box != null ? box : pack));
        read.values.put(CASE_UNIT, box != null ? "BOX" : big);
        if (loose != null && loose.signum() > 0) {
            read.values.put(LOOSE, Quantities.plain(loose));
            read.note(Quantities.format(qty) + " " + big + " + " + Quantities.format(loose) + " loose = " + Quantities.format(pieces)
                    + " pieces (" + pack + " in 1 " + big + (box != null ? ", " + (pack / box) + " boxes of " + box : "") + ")");
        } else {
            read.note(Quantities.format(qty) + " " + big + " = " + Quantities.format(pieces) + " pieces (" + pack + " in 1 " + big
                    + (box != null ? ", " + (pack / box) + " boxes of " + box : "") + ")");
        }
        BigDecimal cost = amount.divide(pieces, 2, RoundingMode.HALF_UP);
        if (cost.signum() <= 0 || cost.compareTo(RowValues.MAX_LINE) > 0) {
            read.unread("The cost " + rupees(cost) + " can't be right.");
            return;
        }
        read.values.put("cost_price", RowValues.rupees(cost));
    }

    /**
     * Cases and loose pieces on one line ("2 CS + 5 EA", owner 22 Nov 2026), kept in pieces as any case
     * line is ({@link #inPieces}): 2 CS of 24 and 5 loose are 53 pieces, each at the amount ÷ 53, with the
     * 5 kept apart ({@link #LOOSE}) for the review to show the two as the bill prints them. The pieces
     * in a case: the bill's (a count it gives or the name's) that the amount agrees with, at a piece's
     * rate or a case's; else the one the amount alone gives; else the bill's own count. None: the line
     * is checked, its cases and loose pieces still apart.
     */
    private static void casesAndLoose(BigDecimal qty, BigDecimal loose, BigDecimal rate, BigDecimal discount,
                                      BigDecimal amount, String name, String unit, BigDecimal piecesRead, Read read) {
        String big = unit == null ? "CASE" : RowValues.fit(unit, 20);
        BigDecimal net = rate == null ? null
                : discount == null ? rate : rate.multiply(HUNDRED.subtract(discount)).divide(HUNDRED, 6, RoundingMode.HALF_UP);
        Integer pack = null;
        if (amount != null && net != null && net.signum() > 0) {
            for (int c : said(name, piecesRead)) {
                BigDecimal size = BigDecimal.valueOf(c);
                BigDecimal atPieceRate = net.multiply(qty.multiply(size).add(loose));
                BigDecimal atCaseRate = net.multiply(qty).add(net.multiply(loose).divide(size, 6, RoundingMode.HALF_UP));
                if (near(atPieceRate, amount) || near(atCaseRate, amount)) {
                    pack = c;
                    break;
                }
            }
            if (pack == null) {
                // A piece's rate: amount ÷ rate = qty × pack + loose. A case's: amount ÷ rate = qty + loose ÷ pack.
                BigDecimal units = amount.divide(net, 6, RoundingMode.HALF_UP);
                pack = whole(units.subtract(loose).divide(qty, 6, RoundingMode.HALF_UP));
                BigDecimal part = units.subtract(qty);
                if (pack == null && part.signum() > 0) pack = whole(loose.divide(part, 6, RoundingMode.HALF_UP));
            }
        }
        if (pack == null && piecesRead != null) pack = whole(piecesRead);
        if (pack == null || amount == null) {
            read.values.put(LOOSE, Quantities.plain(loose));
            read.check(Quantities.format(qty) + " " + big + " and " + Quantities.format(loose) + " loose pieces: "
                    + (pack == null ? "the bill doesn't say how many pieces are in 1 " + big + "." : "the bill has no amount for the line."));
            return;
        }
        if (loose.compareTo(BigDecimal.valueOf(pack)) >= 0) {
            read.check(Quantities.format(loose) + " loose pieces is a whole " + big + " or more (" + pack + " in 1 " + big + "): check it.");
        }
        inPieces(qty, pack, unit, amount, name, loose, read);
    }

    /** A count of 2 or more that's whole to within 0.02 (amounts are to the paisa), else null. */
    private static Integer whole(BigDecimal n) {
        if (n == null) return null;
        BigDecimal r = n.setScale(0, RoundingMode.HALF_UP);
        if (n.subtract(r).abs().compareTo(new BigDecimal("0.02")) > 0) return null;
        return r.compareTo(BigDecimal.valueOf(2)) >= 0 && r.compareTo(BigDecimal.valueOf(MAX_PACK)) < 0 ? r.intValue() : null;
    }

    /** "N(Mx…)" in a name: N boxes of M pieces each ("24(24x17.4g)", "24(42x12.1g)", "2(60x6g)"). */
    private static final Pattern BOXES_IN_NAME = Pattern.compile("(?<![\\d.])(\\d{1,4})\\s*\\(\\s*(\\d{1,4})\\s*[xX×*]");

    /**
     * The pieces in one inner box when the name says a case holds boxes: "24(24x17.4g)" with 576 to a
     * case is boxes of 24. When the box's own count was misread ("24(24x12.4g)" for 1,008 to a case,
     * printed "24(42x12.1g)"), the boxes' count and the case's pieces tell it: 1,008 ÷ 24 = 42 (owner,
     * 15 Nov 2026). "24x300g" (no boxes) is none. Null when there are no boxes.
     */
    static Integer boxSize(String name, int pack) {
        if (name == null) return null;
        List<Integer> outer = new ArrayList<>();
        Matcher m = BOXES_IN_NAME.matcher(RowValues.asciiDigits(name));
        while (m.find()) {
            int boxes = Integer.parseInt(m.group(1));
            int each = Integer.parseInt(m.group(2));
            if (boxes >= 2 && each >= 2 && (long) boxes * each == pack) return each;
            outer.add(boxes);
        }
        for (int boxes : outer) {
            if (boxes >= 2 && pack % boxes == 0 && pack / boxes >= 2) return pack / boxes;
        }
        return null;
    }

    /** The pieces in one billed unit the bill says: the AI's read first, then the counts in the name ("24(24x17.4g)": 576, 24). */
    private static List<Integer> said(String name, BigDecimal piecesRead) {
        List<Integer> out = new ArrayList<>();
        if (piecesRead != null && piecesRead.stripTrailingZeros().scale() <= 0
                && piecesRead.compareTo(BigDecimal.valueOf(2)) >= 0 && piecesRead.compareTo(BigDecimal.valueOf(MAX_PACK)) < 0) {
            out.add(piecesRead.intValue());
        }
        if (name != null) {
            Matcher m = COUNT_IN_NAME.matcher(RowValues.asciiDigits(name));
            List<Integer> counts = new ArrayList<>();
            while (m.find()) counts.add(Integer.parseInt(m.group(1)));
            int product = 1;
            for (int c : counts) {
                if (product < MAX_PACK) product *= Math.max(1, c);
                if (product >= 2 && product < MAX_PACK && !out.contains(product)) out.add(product);
                if (c >= 2 && c < MAX_PACK && !out.contains(c)) out.add(c);
            }
        }
        return out;
    }

    /**
     * The pieces in a case when the rate is a piece's: one the bill says ({@link #said}) whose pieces
     * × the rate come within a quarter of the amount (a scheme discount, the tax: Munch, 2 CS × 576 ×
     * 8.54 = 9,838.08, net 9,623.45), the nearest; else the amount's exact whole multiple, as before.
     */
    static Integer piecePack(BigDecimal qty, BigDecimal net, BigDecimal flat, BigDecimal amount, String name, BigDecimal piecesRead) {
        if (qty == null || net == null || amount == null || qty.signum() <= 0 || net.signum() <= 0 || amount.signum() <= 0) return null;
        BigDecimal one = net.multiply(qty);
        BigDecimal whole = amount.add(flat == null ? BigDecimal.ZERO : flat);
        Integer best = null;
        BigDecimal bestOff = null;
        for (int n : said(name, piecesRead)) {
            BigDecimal ratio = whole.divide(one.multiply(BigDecimal.valueOf(n)), 6, RoundingMode.HALF_UP);
            if (ratio.compareTo(new BigDecimal("0.8")) < 0 || ratio.compareTo(new BigDecimal("1.25")) > 0) continue;
            BigDecimal off = ratio.subtract(BigDecimal.ONE).abs();
            if (bestOff == null || off.compareTo(bestOff) < 0) {
                best = n;
                bestOff = off;
            }
        }
        return best != null ? best : pack(qty, net, flat, amount, name);
    }

    /**
     * The pieces in a big unit when the rate (or the amount) is that unit's: 250 CART at 649.75, "X 180
     * CAKES" (RSPL); Bag 1, Qty 600 at 5,040 (HK Foods). Only for a big unit (CART, CS, BAG, BOX; never
     * PC or KG), from the AI's read, else a count in the name when the MRP is known; a piece then must
     * cost less than its MRP. Null when the bill doesn't say: the line stays in the big unit.
     */
    static Integer unitPack(BigDecimal qty, BigDecimal amount, String unit, String name, BigDecimal piecesRead, String mrpText) {
        if (qty == null || amount == null || qty.signum() <= 0 || amount.signum() <= 0) return null;
        if (unit == null || PIECE_UNITS.contains(unit.toUpperCase(java.util.Locale.ROOT))) return null;
        RowValues.Amount m = mrpText == null ? null : RowValues.amount(mrpText);
        BigDecimal mrp = m != null && m.value().signum() > 0 ? m.value() : priceInName(name);
        List<Integer> said = said(name, piecesRead);
        boolean read = !said.isEmpty() && piecesRead != null && said.get(0) == piecesRead.intValue();
        for (int i = 0; i < said.size(); i++) {
            if (i > 0 || !read) {
                if (mrp == null) break; // a count in the name alone needs the MRP to check it
            }
            int n = said.get(i);
            BigDecimal each = amount.divide(qty.multiply(BigDecimal.valueOf(n)), 4, RoundingMode.HALF_UP);
            if (mrp != null && (each.compareTo(mrp) >= 0 || each.compareTo(mrp.multiply(new BigDecimal("0.2"))) < 0)) continue;
            return n;
        }
        return null;
    }
    /** A pack this size or more is a misread, not a case. */
    private static final int MAX_PACK = 10_000;
    /** A count in a name: the 24 of "24x300g", "24(12x2.1g)", "(24X2X8.25G)", "420x35g". */
    private static final Pattern COUNT_IN_NAME = Pattern.compile("(?<![\\d.])(\\d{1,5})\\s*(?=[xX×*(])");

    /**
     * The pieces in one billed unit when qty × rate (less any discount) isn't the amount but the
     * amount is a whole number N ≥ 2 of it (2 CS × 244.65 = 489.30, amount 11,743.20: N = 24): the
     * rate is a piece's and the qty is cases. Within {@link #near}'s rounding; a count written in the
     * name ("24x300g") wins a tie. Null when there's no such N: never invented.
     */
    static Integer pack(BigDecimal qty, BigDecimal net, BigDecimal flat, BigDecimal amount, String name) {
        if (qty == null || net == null || amount == null || qty.signum() <= 0 || net.signum() <= 0 || amount.signum() <= 0) return null;
        BigDecimal one = net.multiply(qty);
        BigDecimal whole = amount.add(flat == null ? BigDecimal.ZERO : flat);
        BigDecimal ratio = whole.divide(one, 6, RoundingMode.HALF_UP);
        if (ratio.compareTo(new BigDecimal("1.5")) < 0 || ratio.compareTo(BigDecimal.valueOf(MAX_PACK)) >= 0) return null;
        List<Integer> candidates = new ArrayList<>();
        if (name != null) {
            Matcher m = COUNT_IN_NAME.matcher(RowValues.asciiDigits(name));
            List<Integer> counts = new ArrayList<>();
            while (m.find()) counts.add(Integer.parseInt(m.group(1)));
            int product = 1;
            for (int c : counts) {
                candidates.add(c);
                if (product < MAX_PACK) product *= Math.max(1, c);
                candidates.add(product);
            }
        }
        candidates.add(ratio.setScale(0, RoundingMode.HALF_UP).intValueExact());
        Integer best = null;
        BigDecimal bestOff = null;
        for (int n : candidates) {
            if (n < 2 || n >= MAX_PACK) continue;
            BigDecimal off = one.multiply(BigDecimal.valueOf(n)).subtract(whole).abs();
            if (bestOff == null || off.compareTo(bestOff) < 0) {
                best = n;
                bestOff = off;
            }
        }
        if (best == null) return null;
        BigDecimal expected = one.multiply(BigDecimal.valueOf(best)).subtract(flat == null ? BigDecimal.ZERO : flat);
        return near(expected, amount) ? best : null;
    }

    /** A sale line's unit price, and the qty × price check. */
    private static void unitPrice(BigDecimal qty, BigDecimal price, BigDecimal amount, Read read) {
        if (price != null && amount != null) {
            BigDecimal expected = price.multiply(qty);
            if (!near(expected, amount)) {
                read.check(Quantities.format(qty) + " × " + rupees(price) + " = " + rupees(expected)
                        + ", but the amount is " + rupees(amount) + ".");
            }
        } else if (amount != null) {
            read.values.put("unit_price", amount.divide(qty, 2, RoundingMode.HALF_UP));
            read.note("Unit price = amount ÷ qty.");
        } else if (price == null) {
            read.check("No price: add it.");
        }
    }

    @Override
    InterpretedRows finish(Context ctx, List<ImportRow> rows) {
        List<String> notes = new ArrayList<>();
        // The same line twice (same item, qty and price): kept, for the owner to check.
        Map<String, Integer> seen = new HashMap<>();
        List<ImportRow> out = new ArrayList<>(rows.size());
        BigDecimal sum = BigDecimal.ZERO;
        boolean anyAmount = false;
        for (ImportRow r : rows) {
            if (r.status() == ImportRow.Status.OK || r.status() == ImportRow.Status.CHECK) {
                String key = RowValues.key((String) r.values().get("name")) + "|" + r.values().get("qty") + "|"
                        + r.values().getOrDefault("rate", r.values().get("unit_price")) + "|" + r.values().get("amount");
                Integer first = seen.putIfAbsent(key, r.row());
                if (first != null) {
                    List<String> n = new ArrayList<>(r.notes());
                    n.add("The same line as row " + (first + 1) + ": check it isn't counted twice.");
                    r = new ImportRow(r.row(), r.page(), ImportRow.Status.CHECK, r.values(), r.raw(), n, r.match());
                }
                BigDecimal line = lineAmount(r.values());
                if (line != null) {
                    sum = sum.add(line);
                    anyAmount = true;
                }
            }
            out.add(r);
        }
        BigDecimal linesTotal = anyAmount ? RowValues.rupees(sum) : null;

        // The total: a Total row of the table, else the titles.
        List<String> titles = titles(ctx);
        BigDecimal plainTotal = null, grandTotal = null, adjustments = BigDecimal.ZERO;
        int amountCol = ctx.columns.getOrDefault("amount", -1);
        for (Skipped s : ctx.skipped) {
            BigDecimal v = amountOf(s.cells(), amountCol);
            if (v == null) continue;
            String label = label(s.cells(), ctx.nameColumn);
            switch (s.kind()) {
                case TOTAL -> {
                    boolean grand = label.contains("grand") || label.contains("net") || label.contains("payable")
                            || label.contains("final");
                    if (grand) grandTotal = v;
                    else if (plainTotal == null) plainTotal = v;
                    else grandTotal = v; // a second Total row: the one after the taxes
                }
                case DISCOUNT -> adjustments = adjustments.subtract(v.abs());
                case ROUND_OFF -> adjustments = adjustments.add(label.startsWith("less") ? v.abs().negate() : v);
                case TAX, CHARGE -> adjustments = adjustments.add(label.startsWith("less") ? v.abs().negate() : v.abs());
                default -> { }
            }
        }
        for (String t : titles) {
            Object[] found = Headers.total(t);
            if (found == null) continue;
            if ("grand".equals(found[0])) { if (grandTotal == null) grandTotal = (BigDecimal) found[1]; }
            else if (plainTotal == null) plainTotal = (BigDecimal) found[1];
        }
        Integer totalCol = ctx.columns.get("total");
        if (totalCol != null && grandTotal == null) {
            for (ImportRow r : rows) {
                if (totalCol < r.raw().size()) {
                    RowValues.Amount a = RowValues.amount(r.raw().get(totalCol));
                    if (a != null) { grandTotal = a.value(); break; }
                }
            }
        }
        if (linesTotal != null && (plainTotal != null || grandTotal != null)) {
            boolean agrees = (plainTotal != null && closeTotal(linesTotal, plainTotal))
                    || (grandTotal != null && (closeTotal(linesTotal, grandTotal) || closeTotal(linesTotal.add(adjustments), grandTotal)));
            if (!agrees) {
                BigDecimal said = plainTotal != null ? plainTotal : grandTotal;
                notes.add("The lines add up to " + rupees(linesTotal) + ", but the bill's total is " + rupees(said)
                        + ": a line may be missing or misread.");
            }
        }

        // The header: the titles, then any column mapped to a header field.
        String party = Headers.party(titles);
        String number = Headers.number(titles);
        LocalDate date = Headers.date(titles, ctx.today);
        for (ImportRow r : rows) {
            if (party == null) party = cellOf(r, ctx.columns.get("supplier"));
            if (number == null) number = cellOf(r, ctx.columns.get("invoice_number"));
            if (date == null) date = RowValues.date(cellOf(r, ctx.columns.get("date")), ctx.today);
        }
        BigDecimal total = grandTotal != null ? grandTotal : plainTotal;
        DocumentHeader header = header(RowValues.fit(party, 150), RowValues.fit(number, 30), date,
                total == null ? null : RowValues.rupees(total), linesTotal);
        return new InterpretedRows(out, header, notes);
    }

    /** Totals agree within a rupee, or 0.1% (rounding over many lines): a line's worth more is a missing line. */
    private static boolean closeTotal(BigDecimal lines, BigDecimal total) {
        BigDecimal off = lines.subtract(total).abs();
        return off.compareTo(BigDecimal.ONE) <= 0 || off.compareTo(total.abs().movePointLeft(3)) <= 0;
    }

    /** A line's amount: as printed, else qty × cost (or unit price). */
    private static BigDecimal lineAmount(Map<String, Object> v) {
        if (v.get("amount") instanceof BigDecimal a) return a;
        BigDecimal qty = v.get("qty") instanceof BigDecimal q ? q : null;
        BigDecimal each = v.get("cost_price") instanceof BigDecimal c ? c : v.get("unit_price") instanceof BigDecimal u ? u : null;
        return qty != null && each != null ? qty.multiply(each) : null;
    }

    /** A skipped row's amount: its amount column's, else the last amount among its cells. */
    private static BigDecimal amountOf(List<String> cells, int amountCol) {
        if (amountCol >= 0 && amountCol < cells.size()) {
            RowValues.Amount a = RowValues.amount(cells.get(amountCol));
            if (a != null) return a.value();
        }
        for (int i = cells.size() - 1; i >= 0; i--) {
            String c = RowValues.clean(cells.get(i));
            if (c == null || c.contains("%")) continue;
            RowValues.Amount a = RowValues.amount(c);
            if (a != null) return a.value();
        }
        return null;
    }

    /** The words of a skipped row's label cell, for "grand" and "less". */
    private static String label(List<String> cells, int nameCol) {
        StringBuilder s = new StringBuilder();
        for (int i = 0; i < cells.size(); i++) {
            String w = RowFilters.words(cells.get(i));
            if (w != null && (i == nameCol || RowFilters.kindOf(cells.get(i)) != null)) s.append(w).append(' ');
        }
        return s.toString().trim();
    }

    private static String cellOf(ImportRow r, Integer col) {
        if (col == null || col >= r.raw().size()) return null;
        return RowValues.clean(r.raw().get(col));
    }
}
