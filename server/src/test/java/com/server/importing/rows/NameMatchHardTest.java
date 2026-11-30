package com.server.importing.rows;

import com.server.importing.rows.NameMatch.Kind;
import com.server.importing.rows.NameMatch.Product;
import com.server.importing.rows.NameMatch.Result;
import com.server.importing.rows.NameMatch.Token;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Random;
import java.util.Set;
import java.util.function.UnaryOperator;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@link NameMatch} under hard cases (owner, 22 Nov 2026: "test it hard, edge cases and all, so it works
 * fine most of the time"): the ways distributors print names, every GM Sausar product written a dozen
 * ways, a catalogue in any order, thousands of random lines held to the rules, and a big catalogue's speed.
 */
class NameMatchHardTest {

    private static long ids = 1;

    private static Product p(String name, String mrp) {
        return Product.of(ids++, name, mrp == null ? null : new BigDecimal(mrp));
    }

    private static Result find(String line, String mrp, Product... products) {
        return NameMatch.find(line, new BigDecimal(mrp), List.of(products));
    }

    private static List<Token> tokens(String s) {
        return NameMatch.tokens(s);
    }

    /** GM Sausar's own 312 products. */
    static List<Product> catalogue() {
        List<Product> out = new ArrayList<>();
        try (BufferedReader in = new BufferedReader(new InputStreamReader(Objects.requireNonNull(
                NameMatchHardTest.class.getResourceAsStream("/imports/names/gm-catalogue.csv")), StandardCharsets.UTF_8))) {
            in.readLine();
            for (String row; (row = in.readLine()) != null; ) {
                String[] c = row.split(",", -1);
                String mrp = c[c.length - 1].trim();
                out.add(p(c[0].trim(), mrp.isEmpty() ? null : mrp));
            }
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
        return out;
    }

    @Nested
    class HowDistributorsPrintThem {

        @Test
        void apostrophes() {
            Product moms = p("Mom's Magic", "5");
            for (String line : List.of("BRIT MOMS MAGIC 5/-", "MOM'S MAGIC 60G", "MOM’S MAGIC", "mom`s magic")) {
                assertThat(find(line, "5", moms).product()).as(line).isEqualTo(moms);
            }
        }

        @ParameterizedTest(name = "{0} is {1}")
        @CsvSource(delimiter = '|', value = {
                "1,000ML|1000ml", "1,000 GM|1000g", ".5KG|500g", "0.5 KG|500g", "1/2 KG|500g", "1/2KG|500g",
                "1/4 kg|250g", "3/4 LTR|750ml", "24×400G|400g", "2 X 1KG|1000g", "500 Gms.|500g", "1 Ltr.|1000ml",
        })
        void sizesWrittenEveryWay(String text, String size) {
            assertThat(tokens(text)).containsExactly(new Token(Kind.SIZE, size));
        }

        @Test
        void aFractionWithNoUnitAndAPriceStayNumbers() {
            assertThat(tokens("LACTOGEN 1/2")).extracting(Token::text).containsExactly("lactogen", "1", "2");
            assertThat(tokens("MUNCH 10/-")).extracting(Token::text).containsExactly("munch", "10");
            assertThat(tokens("Rs.10/-")).extracting(Token::text).containsExactly("rs", "10");
            assertThat(tokens("@ 10")).extracting(Token::text).containsExactly("10");
        }

        @Test
        void noDotOneIsTheStageOne() {
            assertThat(tokens("GODREJ NO.1 SANDAL")).extracting(Token::text).containsExactly("godrej", "no", "1", "sandal");
            Product godrej = p("Godrej No 1", "40");
            for (String line : List.of("GODREJ NO.1 SANDAL 100G", "GODREJ NO1 LIME", "GODREJ NO 1 (40/-) SOAP", "GOD. NO-1 GODREJ")) {
                assertThat(find(line, "40", godrej).product()).as(line).isEqualTo(godrej);
            }
            assertThat(find("GODREJ FAIRGLOW", "40", godrej).product()).isNull();
        }

        @Test
        void aPackWordAfterACountStillNamesTheItem() {
            Product masala = p("Maggi Masala", "5");
            Product sachet = p("Maggi Masala Sachet", "5");
            assertThat(find("MAGGI MASALA 1 SACHET", "5", masala, sachet).product()).isEqualTo(sachet);
            Product barOne = p("Bar One", "200");
            Product jar = p("Bar One Jar", "200");
            assertThat(find("BAR ONE 1 JAR 40X", "200", barOne, jar).product()).isEqualTo(jar);
            Product vim = p("Vim Bar", "10");
            assertThat(find("VIM 4 BAR 10/-", "10", vim).product()).isEqualTo(vim);
        }

        @Test
        void numbersThatAreTheName() {
            Product fiveStar = p("5 Star", "10");
            for (String line : List.of("CADBURY 5STAR 10/-", "CADBURY 5 STAR 22G", "5-STAR 10")) {
                assertThat(find(line, "10", fiveStar).product()).as(line).isEqualTo(fiveStar);
            }
            assertThat(find("CADBURY FIVE STAR", "10", fiveStar).product()).isNull();
            Product b1012 = p("Battery 1012", "20");
            Product b1015 = p("Battery 1015", "20");
            assertThat(find("EVEREADY BATTERY 1012 RED", "20", b1012, b1015).product()).isEqualTo(b1012);
            assertThat(find("EVEREADY BATTERY 1015 BLUE", "20", b1012, b1015).product()).isEqualTo(b1015);
            assertThat(find("EVEREADY BATTERY 1045", "20", b1012, b1015).product()).isNull();
        }

        @Test
        void wordsJoinedOrSplitByHyphensAndDots() {
            Product parleG = p("Parle-G", "5");
            for (String line : List.of("PARLE G 5/-", "PARLE-G 5RS", "PARLEG 55G", "Parle.G")) {
                assertThat(find(line, "5", parleG).product()).as(line).isEqualTo(parleG);
            }
            Product gold = p("Parle-G Gold", "10");
            Product plain = p("Parle-G", "10");
            assertThat(find("PARLE-G GOLD 10/-", "10", plain, gold).product()).isEqualTo(gold);
            assertThat(find("PARLE-G 10/- 100G", "10", plain, gold).product()).isEqualTo(plain);
            Product cola = p("Coca-Cola", "20");
            for (String line : List.of("COCA COLA 250ML", "COCACOLA PET 250 ML", "Coca-Cola")) {
                assertThat(find(line, "20", cola).product()).as(line).isEqualTo(cola);
            }
        }

        @Test
        void aSizeInAnotherUnitOfItsKind_neverOfAnotherKind() {
            Product ghee = p("Ghee 1kg", "650");
            assertThat(find("AMUL GHEE 1000 GM TIN", "650", ghee).product()).isEqualTo(ghee);
            assertThat(find("AMUL GHEE 1 KG", "650", ghee).product()).isEqualTo(ghee);
            assertThat(find("AMUL GHEE 1 LTR POUCH", "650", ghee).product()).isNull();
            assertThat(find("AMUL GHEE 500 GM", "650", ghee).product()).isNull();
        }

        @Test
        void mrpMustBeTheSameToThePaisa() {
            Product l1 = p("Lactogen 1", "440");
            assertThat(find("LACTOGEN PRO1", "440.00", l1).product()).isEqualTo(l1);
            assertThat(find("LACTOGEN PRO1", "439.99", l1).product()).isNull();
            assertThat(find("LACTOGEN PRO1", "440.01", l1).product()).isNull();
        }

        @Test
        void nothingReadableFindsNothing() {
            Product any = p("Maggi", "5");
            for (String line : List.of("???", "@#$%", "-", "24X 100G", "5/-", "IN NR WS")) {
                assertThat(find(line, "5", any).product()).as(line).isNull();
            }
        }

        @Test
        void aVeryLongLineIsReadQuickly() {
            String line = "MAGGI MASALA ".repeat(200) + "1KG";
            long t = System.nanoTime();
            Result r = find(line, "5", p("Maggi Masala", "5"));
            assertThat(r.product()).isNotNull();
            assertThat((System.nanoTime() - t) / 1_000_000).isLessThan(500);
        }

        @Test
        void otherScriptsAreTheirOwnWords() {
            Product masala = p("Maggi Masala", "5");
            // "मसाला" isn't "masala" written in English letters: only "Maggi" is on the line, so it doesn't fit.
            assertThat(find("MAGGI मसाला", "5", masala).product()).isNull();
            Product hindi = p("मैगी मसाला", "5");
            assertThat(find("मैगी मसाला 6G", "5", hindi).product()).isEqualTo(hindi);
        }
    }

    @Nested
    class TheAiSaysAnotherKind {

        @ParameterizedTest(name = "{0} for {1} on {2}: {3}")
        @CsvSource(delimiter = '|', value = {
                "Maggi Ketchup|Maggi|MAGGI TOMATO KETCHUP SACHET 5/-|true",
                "Maggi Masala|Maggi|MAGGI MASALA-AE-MAGIC 6G|true",
                "Maggi|Maggi|MAGGI 2MIN NOODLES|false",
                "Maggi|Maggi Masala|MAGGI MASALA-AE-MAGIC|false",
                "Lactogen Pro 1|Lactogen 1|LACTOGEN PRO1 BIB|false",
                "Kitkat|Kit Kat|KITKAT 2F|false",
                "Kit Kat|Kitkat|KIT KAT 2F|false",
                "Nestle Munch|Munch|NESTLE MUNCH 5/-|false",
                "Maggi Atta Noodles|Maggi Atta Noodle|MAGGI ATTA NOODLES|false",
                "Bar One Jar|Bar One|BAR ONE JAR|false",
                "Maggi 2|Maggi|MAGGI 2MIN|false",
                "Choco Eclairs|Nestle Eclairs|NESTLE CHOCO ECLAIRS|true",
                "MAGGI|maggi|MAGGI|false",
                "Everest|Pav Bhaji Masala 100g|EVEREST PAV BHAJI MASALA 100G|false",
                "Mdh|Kitchen King 100g|MDH KITCHEN KING 100G|false",
                "Brit|Bourbon|BRIT BOURBON 10/-|false",
                "Sunfeast|Marie Light|SUNFEAST MARIE LIGHT 10/-|false",
                "Eveready Battery|Battery 1015|EVEREADY BATTERY 1015|false",
                "Brooke Bond Red Label|Red Label 250g|BROOKE BOND RED LABEL TEA 250G|false",
                "Dove Shampoo|Dove Soap|DOVE SOAP SHAMPOO COMBO|true",
                "Surf Excel Powder|Surf Excel Bar|SURF EXCEL BAR POWDER|true",
        })
        void saysMore(String said, String product, String line, boolean more) {
            assertThat(NameMatch.saysMore(said, p(product, "5"), line)).isEqualTo(more);
        }

        @Test
        void nothingSaidSaysNothing() {
            assertThat(NameMatch.saysMore(null, p("Maggi", "5"), "MAGGI")).isFalse();
            assertThat(NameMatch.saysMore("  ", p("Maggi", "5"), "MAGGI")).isFalse();
            assertThat(NameMatch.saysMore("Maggi", null, "MAGGI")).isFalse();
            assertThat(NameMatch.saysMore("Maggi Ketchup", p("Maggi", "5"), null)).isTrue();
        }
    }

    @Nested
    class EveryGmProductWrittenADozenWays {

        private final List<Product> catalogue = catalogue();

        /** Ways a distributor writes a name; true when the way adds no words of its own. */
        private record Way(String name, UnaryOperator<String> write, boolean sameWords) {}

        private final List<Way> ways = List.of(
                new Way("upper case, a count, a size and a code", n -> n.toUpperCase(Locale.ROOT) + " 24X 999G IN", true),
                new Way("lower case, tabs and spaces", n -> "  " + n.toLowerCase(Locale.ROOT).replace(" ", " \t ") + "  ", true),
                new Way("words reversed", n -> String.join(" ", reversed(n.split("\\s+"))), true),
                new Way("hyphens between words", n -> n.toUpperCase(Locale.ROOT).replace(' ', '-'), true),
                new Way("in brackets with dots", n -> "(" + n.toUpperCase(Locale.ROOT).replace(" ", ".") + ") [NR]", true),
                new Way("first two words run together", NameMatchHardTest::joinFirstTwo, true),
                new Way("size in another unit", NameMatchHardTest::otherUnit, true),
                new Way("last word plural", NameMatchHardTest::plural, true),
                new Way("a maker's code in front", n -> "ZQXV " + n.toUpperCase(Locale.ROOT), false),
                new Way("a price after it", n -> n.toUpperCase(Locale.ROOT) + " RS.99/- @99", true),
                new Way("a pack count after it", n -> n + " 12X100ML 6'S 2 DZ", true),
                new Way("thousands comma and fraction", n -> n.toUpperCase(Locale.ROOT) + " 1,999 GM 1/3 KG", true));

        @Test
        void eachWayFindsTheProduct_neverAnotherAlone() {
            List<String> wrong = new ArrayList<>();
            int lines = 0;
            for (Product own : catalogue) {
                if (own.mrp() == null) continue;
                for (Way way : ways) {
                    String line = way.write().apply(own.name());
                    Result r = NameMatch.find(line, own.mrp(), catalogue);
                    lines++;
                    boolean found = r.product() == own || r.choices().contains(own);
                    if (!found) {
                        wrong.add(way.name() + ": " + own.name() + " @" + own.mrp() + " as \"" + line + "\" -> "
                                + (r.product() != null ? r.product().name() : r.choices().stream().map(Product::name).toList()));
                    } else if (way.sameWords() && r.product() == own && r.weak()) {
                        wrong.add(way.name() + ": " + own.name() + " marked weak on its own words");
                    }
                }
            }
            assertThat(wrong).as("of %d lines", lines).isEmpty();
            assertThat(lines).isGreaterThan(3000);
        }

        @Test
        void theCatalogueInAnyOrderGivesTheSameAnswers() {
            List<String> lines = new ArrayList<>();
            List<BigDecimal> mrps = new ArrayList<>();
            for (Product own : catalogue) {
                if (own.mrp() == null) continue;
                lines.add(own.name().toUpperCase(Locale.ROOT) + " 24X");
                mrps.add(own.mrp());
                lines.add("MAGGI MASALA " + own.name().toUpperCase(Locale.ROOT)); // mixtures too
                mrps.add(own.mrp());
            }
            List<String> first = answers(catalogue, lines, mrps);
            for (long seed = 1; seed <= 5; seed++) {
                List<Product> shuffled = new ArrayList<>(catalogue);
                Collections.shuffle(shuffled, new Random(seed));
                assertThat(answers(shuffled, lines, mrps)).as("seed %d", seed).isEqualTo(first);
            }
        }

        private List<String> answers(List<Product> products, List<String> lines, List<BigDecimal> mrps) {
            List<String> out = new ArrayList<>();
            for (int i = 0; i < lines.size(); i++) {
                Result r = NameMatch.find(lines.get(i), mrps.get(i), products);
                out.add(r.product() != null ? "P" + r.product().id() + (r.weak() ? "w" : "")
                        : "C" + r.choices().stream().map(Product::id).sorted().toList());
            }
            return out;
        }
    }

    /** Thousands of random lines from the catalogue's own words, each answer held to the rules. */
    @Nested
    class RandomLines {

        private final List<Product> catalogue = catalogue();

        @Test
        void everyAnswerKeepsTheRules() {
            List<String> vocabulary = new ArrayList<>(new LinkedHashSet<>(catalogue.stream()
                    .flatMap(c -> List.of(c.name().split("\\s+")).stream()).toList()));
            List<BigDecimal> mrps = catalogue.stream().map(Product::mrp).filter(Objects::nonNull).distinct().toList();
            List<String> noise = List.of("24X", "100G", "1KG", "IN", "NR", "5/-", "STG2", "PRO1", "(NEW)", "500 ML", "2F", "BIB");
            Random random = new Random(22_11_2026);
            List<String> broken = new ArrayList<>();
            int found = 0;
            int asked = 0;
            for (int n = 0; n < 20_000; n++) {
                StringBuilder line = new StringBuilder();
                int words = 1 + random.nextInt(6);
                for (int w = 0; w < words; w++) {
                    line.append(random.nextInt(4) == 0 ? noise.get(random.nextInt(noise.size()))
                            : vocabulary.get(random.nextInt(vocabulary.size()))).append(' ');
                }
                String text = random.nextBoolean() ? line.toString().toUpperCase(Locale.ROOT) : line.toString();
                BigDecimal mrp = mrps.get(random.nextInt(mrps.size()));
                Result r = NameMatch.find(text, mrp, catalogue);
                Result again = NameMatch.find(text, mrp, catalogue);
                if (!Objects.equals(r, again)) broken.add("not the same twice: " + text);
                if (r.product() != null) {
                    found++;
                    if (r.product().mrp().compareTo(mrp) != 0) broken.add("another MRP: " + text + " -> " + r.product().name());
                    if (!onTheLine(r.product(), text)) broken.add("not on the line: " + text + " -> " + r.product().name());
                    if (!r.choices().isEmpty()) broken.add("a product and choices: " + text);
                    if (!r.fit().contains(r.product())) broken.add("the product isn't among those that fit: " + text);
                    // No product with more words that are all on the line as whole words, at that MRP.
                    for (Product other : r.fit()) {
                        if (other != r.product() && wordsOf(other).containsAll(wordsOf(r.product()))
                                && wordsOf(other).size() > wordsOf(r.product()).size()) {
                            broken.add("a wider one fits: " + text + " -> " + r.product().name() + ", not " + other.name());
                        }
                    }
                } else if (!r.choices().isEmpty()) {
                    asked++;
                    if (r.choices().size() < 2) broken.add("one choice: " + text);
                    for (Product c : r.choices()) {
                        if (c.mrp().compareTo(mrp) != 0) broken.add("a choice at another MRP: " + text);
                        if (!onTheLine(c, text)) broken.add("a choice not on the line: " + text + " -> " + c.name());
                    }
                }
                if (broken.size() > 20) break;
            }
            assertThat(broken).isEmpty();
            // The lines are random: some find a product, some are asked about, most find none.
            assertThat(found).isGreaterThan(100);
            assertThat(asked).isGreaterThanOrEqualTo(0);
        }

        /** The product's letters words are each on the line (case aside, run together allowed), its numbers and sizes too. */
        private boolean onTheLine(Product product, String line) {
            List<Token> lineTokens = NameMatch.tokens(line);
            String letters = lineTokens.stream().filter(t -> t.kind() == Kind.WORD).map(Token::text).reduce("", String::concat);
            for (Token t : product.tokens()) {
                if (t.kind() == Kind.WORD) {
                    String w = t.text();
                    String stem = w.endsWith("s") && w.length() >= 4 ? w.substring(0, w.length() - 1) : w;
                    if (!letters.contains(stem)) return false;
                } else if (!lineTokens.contains(t)) {
                    return false;
                }
            }
            return true;
        }

        private Set<String> wordsOf(Product product) {
            Set<String> out = new HashSet<>();
            for (Token t : product.tokens()) out.add(t.kind() + ":" + t.text());
            return out;
        }
    }

    @Nested
    class Speed {

        @Test
        void fiveThousandProductsAndThreeHundredLinesInUnderTwoSeconds() {
            List<Product> big = new ArrayList<>();
            List<Product> gm = catalogue();
            for (int copy = 0; copy < 17; copy++) {
                for (Product c : gm) big.add(p(c.name() + (copy == 0 ? "" : " V" + copy), c.mrp() == null ? null : c.mrp().toPlainString()));
            }
            assertThat(big.size()).isGreaterThan(5000);
            long t = System.nanoTime();
            int matched = 0;
            for (int i = 0; i < 300; i++) {
                Product own = gm.get(i % gm.size());
                if (own.mrp() == null) continue;
                Result r = NameMatch.find(own.name().toUpperCase(Locale.ROOT) + " 24X 100G IN", own.mrp(), big);
                if (r.product() != null || !r.choices().isEmpty()) matched++;
            }
            long ms = (System.nanoTime() - t) / 1_000_000;
            assertThat(matched).isGreaterThan(250);
            assertThat(ms).as("ms for 300 lines against %d products", big.size()).isLessThan(2000);
        }
    }

    private static String[] reversed(String[] words) {
        List<String> list = new ArrayList<>(List.of(words));
        Collections.reverse(list);
        return list.toArray(new String[0]);
    }

    /** "Kit Kat 2F" as "KITKAT 2F": the first two words of letters run together. */
    static String joinFirstTwo(String name) {
        String[] w = name.toUpperCase(Locale.ROOT).trim().split("\\s+");
        if (w.length < 2 || !w[0].chars().allMatch(Character::isLetter) || !w[1].chars().allMatch(Character::isLetter)) {
            return name.toUpperCase(Locale.ROOT);
        }
        StringBuilder sb = new StringBuilder(w[0]).append(w[1]);
        for (int i = 2; i < w.length; i++) sb.append(' ').append(w[i]);
        return sb.toString();
    }

    /** "Ghee 1kg" as "GHEE 1000 GM", "Oil 1L" as "OIL 1000 ML", "Besan 500g" as "BESAN 0.5 KG". */
    static String otherUnit(String name) {
        String u = name.toUpperCase(Locale.ROOT);
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("(\\d+(?:\\.\\d+)?)\\s*(KG|G|GM|L|LTR|ML)\\b").matcher(u);
        if (!m.find()) return u;
        BigDecimal n = new BigDecimal(m.group(1));
        String to = switch (m.group(2)) {
            case "KG" -> n.multiply(new BigDecimal(1000)).stripTrailingZeros().toPlainString() + " GM";
            case "G", "GM" -> n.divide(new BigDecimal(1000)).stripTrailingZeros().toPlainString() + " KG";
            case "L", "LTR" -> n.multiply(new BigDecimal(1000)).stripTrailingZeros().toPlainString() + " ML";
            default -> n.divide(new BigDecimal(1000)).stripTrailingZeros().toPlainString() + " LTR";
        };
        return u.substring(0, m.start()) + to + u.substring(m.end());
    }

    /** The last word of letters (3 or more, not ending in S) made plural. */
    static String plural(String name) {
        String[] w = name.toUpperCase(Locale.ROOT).trim().split("\\s+");
        for (int i = w.length - 1; i >= 0; i--) {
            if (w[i].length() >= 3 && w[i].chars().allMatch(Character::isLetter) && !w[i].endsWith("S")) {
                w[i] = w[i] + "S";
                break;
            }
        }
        return String.join(" ", w);
    }
}
