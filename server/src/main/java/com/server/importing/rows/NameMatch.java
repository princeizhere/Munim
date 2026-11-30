package com.server.importing.rows;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A bill line's product among the firm's own, by the firm's own names (owner, 22 Nov 2026: "MAGGI
 * MASALA-AE-MAGIC" at 5 is the firm's "Maggi Masala", never its "Maggi" noodles; "LACTOGEN PRO1" is
 * its "Lactogen 1"). Plain rules, no AI:
 * <ul>
 *   <li>a product fits a line when every word of its name is on the line, at the line's MRP. Words
 *       are compared case aside; "KITKAT" is "Kit Kat" and "MILKY BAR" is "Milkybar" (words run
 *       together); "NOODLE" is "Noodles";</li>
 *   <li>a stage number counts on its own or after its word ("Lactogen 1": "PRO1", "STG 1"); a size
 *       only as a size, in any unit of its kind ("1KG" is "1000g", never the stage "1"); a pack
 *       count is never a word ("24x", "2F", "4PK");</li>
 *   <li>of the products that fit, the one whose words cover all the others' wins ("Maggi Masala"
 *       over "Maggi"). When two fit and neither covers the other, or two have the same name, the
 *       line has {@link Result#choices()} for the owner to pick from, never a guess;</li>
 *   <li>a product that covers less than half of the line's own words is {@link Result#weak()}: the
 *       owner checks it ("Maggi" for "MAGGI MASALA-AE-MAGIC" when the firm has no "Maggi Masala").</li>
 * </ul>
 */
public final class NameMatch {

    private NameMatch() {}

    /** A firm's product, its name made into words once. */
    public record Product(long id, String name, BigDecimal mrp, List<Token> tokens) {
        public static Product of(long id, String name, BigDecimal mrp) {
            return new Product(id, name, mrp, NameMatch.tokens(name));
        }
    }

    /**
     * What a line's name and MRP find: the product ({@code weak} when it covers few of the line's
     * words), or the products it could be ({@code choices}, two or more), or neither; {@code fit} is
     * every product whose words are all on the line, the narrower ones too ("Maggi" under "Maggi Masala").
     */
    public record Result(Product product, boolean weak, List<Product> choices, List<Product> fit) {
        static final Result NONE = new Result(null, false, List.of(), List.of());
    }

    /** A word of a name: letters, a number, or a size with its unit ("1000g", "500ml", "110mm"). */
    public record Token(Kind kind, String text) {}

    public enum Kind { WORD, NUMBER, SIZE }

    /** Letters (a Hindi word's vowel signs with them), or a number with its decimals ("41.5"): "PRO1" is PRO and 1, "24x400g" is 24, x, 400, g. */
    private static final Pattern PIECE = Pattern.compile("\\d+(?:\\.\\d+)?|(?<![\\p{L}\\p{N}])\\.\\d+|[\\p{L}\\p{M}]+");
    /** "1,000 ML": a thousands comma, left out. */
    private static final Pattern THOUSANDS = Pattern.compile("(?<=\\d),(?=\\d{3}(?!\\d))");
    /** "1/2 KG": a fraction before a size's unit. */
    private static final Pattern FRACTION = Pattern.compile(
            "(?<![\\d.])(\\d+)\\s*/\\s*(\\d+)(?=\\s*(?:kg|kgs|g|gm|gms|l|lt|ltr|litre|liter|ml)(?![\\p{L}]))");

    /** A size's unit and how many of its base unit (g, ml, mm) it is. */
    private static final Map<String, Unit> UNITS = new HashMap<>();

    private record Unit(String base, BigDecimal times) {}

    static {
        unit("g", "g", "1", "g", "gm", "gms", "gr", "grm", "gram", "grams");
        unit("g", "g", "1000", "kg", "kgs", "kilo", "kilos");
        unit("g", "g", "0.001", "mg");
        unit("ml", "ml", "1", "ml", "mls");
        unit("ml", "ml", "1000", "l", "lt", "ltr", "ltrs", "litre", "litres", "liter", "liters");
        unit("mm", "mm", "1", "mm");
        unit("mm", "mm", "10", "cm");
        unit("mm", "mm", "1000", "m", "mtr", "mtrs", "meter", "metre");
    }

    private static void unit(String kind, String base, String times, String... names) {
        for (String n : names) UNITS.put(n, new Unit(base, new BigDecimal(times)));
    }

    /** After a number, a pack count, never a word or a stage: "24x", "2F" (fingers), "4PK", "60PC", "2 DZ". */
    private static final Set<String> COUNTS = Set.of("x", "f", "pk", "pks", "pc", "pcs", "n", "nos", "s",
            "u", "units", "dz", "doz", "dozen", "cs", "ctn", "ply");
    /**
     * After a number, its count is left out but the word kept: it may be part of a name ("1 SACHET" of the
     * firm's "Maggi Masala Sachet", "1 JAR" of its "Bar One Jar", "4 BAR" of its "Vim Bar").
     */
    private static final Set<String> PACKS = Set.of("pack", "packs", "pkt", "pkts", "pouch", "pouches", "sachet", "sachets",
            "box", "boxes", "bag", "bags", "jar", "jars", "tin", "tins", "bottle", "bottles", "btl", "can", "cans",
            "roll", "rolls", "bar", "bars", "tube", "tubes", "strip", "strips");

    /**
     * Words that say nothing of what the item is, left out of the half a product must cover: the
     * packing, price and print words ({@link LineRows}' own), stage words, "2 MIN" and the like.
     */
    private static final Set<String> NOT_THE_ITEM = Set.of("bib", "box", "jar", "tin", "pch", "pkt", "pack", "pouch",
            "btl", "bottle", "can", "ws", "nr", "in", "pr", "off", "rs", "new", "free", "mrp", "pc", "pcs", "cs",
            "case", "festive", "pro", "stg", "stage", "step", "no", "number", "plus", "min", "minn", "minute",
            "sachet", "and", "of", "the", "with", "x", "pk", "ctn", "carton", "bag", "pp", "inr", "only", "offer");

    /**
     * The firm's product the line names, by {@code products}' own names (each at its MRP). A line
     * with no MRP finds none here: a product is its name and MRP, and the line's own name decides.
     */
    public static Result find(String lineName, BigDecimal lineMrp, List<Product> products) {
        if (lineName == null || lineName.isBlank() || lineMrp == null || lineMrp.signum() <= 0 || products.isEmpty()) {
            return Result.NONE;
        }
        Line line = new Line(tokens(lineName));
        List<Product> fit = new ArrayList<>();
        List<BitSet> covered = new ArrayList<>();
        for (Product p : products) {
            if (p.mrp() == null || p.mrp().compareTo(lineMrp) != 0 || p.tokens().isEmpty()) continue;
            BitSet c = line.cover(p.tokens());
            if (c == null) continue;
            fit.add(p);
            covered.add(c);
        }
        if (fit.isEmpty()) return Result.NONE;
        // The ones no other covers more of: one is the product; two or more, the owner picks.
        List<Integer> widest = new ArrayList<>();
        for (int i = 0; i < fit.size(); i++) {
            boolean under = false;
            for (int j = 0; j < fit.size() && !under; j++) {
                if (i != j && within(covered.get(i), covered.get(j)) && !covered.get(i).equals(covered.get(j))) under = true;
            }
            if (!under) widest.add(i);
        }
        if (widest.size() == 1) {
            int i = widest.get(0);
            return new Result(fit.get(i), line.weak(covered.get(i)), List.of(), List.copyOf(fit));
        }
        List<Product> choices = new ArrayList<>();
        for (int i : widest) choices.add(fit.get(i));
        choices.sort((a, b) -> a.name().compareToIgnoreCase(b.name()));
        return new Result(null, false, choices, List.copyOf(fit));
    }

    /** Makers' names, never what the item is: the AI may write one with the brand ("Nestle Munch"). */
    private static final Set<String> MAKERS = Set.of("nestle", "hul", "hindustan", "unilever", "mondelez", "itc", "pg",
            "ltd", "limited", "india", "co", "company", "brand");

    /**
     * True when the AI's short name for a line says a kind of item the matched product's name doesn't
     * (owner, 22 Nov 2026: "Maggi Ketchup" for a sachet matched to the firm's "Maggi" noodles): a word of
     * 3 letters or more, not a packing, print, stage or maker's word, that isn't one of the product's
     * words, its plural or singular, or part of its words run together ("Kitkat" for "Kit Kat"). A word
     * the line prints before the product's own words is its maker, not its kind ("EVEREST PAV BHAJI
     * MASALA", "BRIT BOURBON", "BROOKE BOND RED LABEL"): the AI often gives the maker as the name.
     */
    public static boolean saysMore(String said, Product product, String lineName) {
        if (said == null || said.isBlank() || product == null) return false;
        List<String> own = new ArrayList<>();
        for (Token t : product.tokens()) if (t.kind() == Kind.WORD) own.add(t.text());
        String together = String.join("", own);
        List<Token> line = tokens(lineName);
        int start = line.size();
        for (int i = 0; i < line.size() && start == line.size(); i++) {
            Token t = line.get(i);
            if (t.kind() == Kind.WORD && (own.contains(t.text()) || together.startsWith(t.text()) || t.text().startsWith(together))) start = i;
        }
        for (Token t : tokens(said)) {
            String w = t.text();
            if (t.kind() != Kind.WORD || w.length() < 3 || NOT_THE_ITEM.contains(w) || MAKERS.contains(w)) continue;
            boolean known = own.contains(w) || together.contains(w)
                    || (w.endsWith("s") && own.contains(w.substring(0, w.length() - 1))) || own.contains(w + "s");
            if (known) continue;
            int at = line.indexOf(t);
            if (at >= 0 && at < start) continue; // printed before the product's words: its maker
            return true;
        }
        return false;
    }

    /** True when every position of {@code a} is in {@code b}. */
    private static boolean within(BitSet a, BitSet b) {
        BitSet rest = (BitSet) a.clone();
        rest.andNot(b);
        return rest.isEmpty();
    }

    /** A name's words (see the class's rules), in order. */
    public static List<Token> tokens(String name) {
        List<Token> out = new ArrayList<>();
        if (name == null) return out;
        // "MOM'S" is "moms"; "24×400G" is "24x400g"; "1,000" is 1000; "1/2 KG" is 0.5 KG.
        String s = name.toLowerCase(Locale.ROOT).replaceAll("['’‘`]", "").replace('×', 'x');
        s = THOUSANDS.matcher(s).replaceAll("");
        Matcher f = FRACTION.matcher(s);
        StringBuilder sb = new StringBuilder();
        while (f.find()) {
            BigDecimal over = new BigDecimal(f.group(2));
            String value = over.signum() == 0 ? f.group(0)
                    : plain(new BigDecimal(f.group(1)).divide(over, 3, java.math.RoundingMode.HALF_UP)) + " ";
            f.appendReplacement(sb, Matcher.quoteReplacement(value));
        }
        f.appendTail(sb);
        List<String> pieces = new ArrayList<>();
        Matcher m = PIECE.matcher(sb.toString());
        while (m.find()) pieces.add(m.group());
        for (int i = 0; i < pieces.size(); i++) {
            String p = pieces.get(i);
            if (!Character.isDigit(p.charAt(0)) && p.charAt(0) != '.') {
                out.add(new Token(Kind.WORD, p));
                continue;
            }
            String next = i + 1 < pieces.size() ? pieces.get(i + 1) : null;
            Unit unit = next == null ? null : UNITS.get(next);
            if (unit != null) {
                BigDecimal size = new BigDecimal(p).multiply(unit.times());
                out.add(new Token(Kind.SIZE, plain(size) + unit.base()));
                i++;
            } else if (next != null && COUNTS.contains(next)) {
                i++; // a pack count: neither a word nor a stage
            } else if (next != null && PACKS.contains(next)) {
                // the count left out; the pack word comes next as a word
            } else {
                out.add(new Token(Kind.NUMBER, plain(new BigDecimal(p))));
            }
        }
        return out;
    }

    private static String plain(BigDecimal n) {
        return n.signum() == 0 ? "0" : n.stripTrailingZeros().toPlainString();
    }

    /** A line's words, and where each word, number or size is, for a product's words to be found in. */
    private static final class Line {
        private final List<Token> tokens;
        /** Each word, and each two or three in a row run together ("kit"+"kat"), with the positions it takes. */
        private final Map<String, List<BitSet>> words = new HashMap<>();
        private final Map<String, List<BitSet>> others = new HashMap<>();

        Line(List<Token> tokens) {
            this.tokens = tokens;
            for (int i = 0; i < tokens.size(); i++) {
                Token t = tokens.get(i);
                if (t.kind() != Kind.WORD) {
                    others.computeIfAbsent(t.kind() + ":" + t.text(), k -> new ArrayList<>()).add(at(i, i));
                    continue;
                }
                StringBuilder joined = new StringBuilder();
                for (int j = i; j < tokens.size() && j < i + 3 && tokens.get(j).kind() == Kind.WORD; j++) {
                    joined.append(tokens.get(j).text());
                    words.computeIfAbsent(joined.toString(), k -> new ArrayList<>()).add(at(i, j));
                }
            }
        }

        private static BitSet at(int from, int to) {
            BitSet b = new BitSet();
            b.set(from, to + 1);
            return b;
        }

        /** The line positions a product's words take, each word once; null when one isn't on the line. */
        BitSet cover(List<Token> product) {
            BitSet used = new BitSet();
            for (int i = 0; i < product.size(); ) {
                Token t = product.get(i);
                if (t.kind() != Kind.WORD) {
                    if (!take(others.get(t.kind() + ":" + t.text()), used)) return null;
                    i++;
                    continue;
                }
                // The word, or it and the next one or two run together ("Kit Kat" on "KITKAT").
                int took = 0;
                StringBuilder joined = new StringBuilder();
                for (int n = 1; n <= 3 && i + n <= product.size() && product.get(i + n - 1).kind() == Kind.WORD; n++) {
                    joined.append(product.get(i + n - 1).text());
                    if (take(wordAt(joined.toString()), used)) {
                        took = n;
                        break;
                    }
                }
                if (took == 0) return null;
                i += took;
            }
            return used;
        }

        /** A word's places on the line, its plural or singular too ("Noodle" on "NOODLES"). */
        private List<BitSet> wordAt(String w) {
            List<BitSet> found = new ArrayList<>(words.getOrDefault(w, List.of()));
            if (w.length() >= 4 && w.endsWith("s")) found.addAll(words.getOrDefault(w.substring(0, w.length() - 1), List.of()));
            else if (w.length() >= 3 && !w.endsWith("s")) found.addAll(words.getOrDefault(w + "s", List.of()));
            return found;
        }

        /** Takes the first place not taken yet. */
        private static boolean take(List<BitSet> places, BitSet used) {
            if (places == null) return false;
            for (BitSet p : places) {
                if (!p.intersects(used)) {
                    used.or(p);
                    return true;
                }
            }
            return false;
        }

        /** The product covers less than half of the line's own words (those that say what the item is). */
        boolean weak(BitSet covered) {
            int own = 0;
            int hit = 0;
            for (int i = 0; i < tokens.size(); i++) {
                Token t = tokens.get(i);
                if (t.kind() != Kind.WORD || t.text().length() < 3 || NOT_THE_ITEM.contains(t.text())) continue;
                own++;
                if (covered.get(i)) hit++;
            }
            return own > 0 && hit * 2 < own;
        }
    }
}
