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
import java.util.List;
import java.util.Objects;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * A bill line's product by the firm's own names ({@link NameMatch}; owner, 22 Nov 2026: "MAGGI
 * MASALA-AE-MAGIC" at 5 is the firm's "Maggi Masala", never its "Maggi" noodles).
 */
class NameMatchTest {

    private static long ids = 1;

    private static Product p(String name, String mrp) {
        return Product.of(ids++, name, mrp == null ? null : new BigDecimal(mrp));
    }

    private static Result find(String line, String mrp, Product... products) {
        return NameMatch.find(line, mrp == null ? null : new BigDecimal(mrp), List.of(products));
    }

    private static List<String> texts(String name) {
        return NameMatch.tokens(name).stream().map(t -> t.kind() + ":" + t.text()).toList();
    }

    @Nested
    class Words {

        @Test
        void stageAfterItsWordIsANumber_sizeIsASize_packCountIsLeftOut() {
            assertThat(texts("LACTOGEN PRO1 BIB 24x400g INNW")).containsExactly(
                    "WORD:lactogen", "WORD:pro", "NUMBER:1", "WORD:bib", "SIZE:400g", "WORD:innw");
        }

        @ParameterizedTest(name = "{0} is {1}")
        @CsvSource({
                "1KG, 1000g", "1 kg, 1000g", "1 Kgs, 1000g", "0.5kg, 500g", "500 GM, 500g", "500gms, 500g",
                "41.5G, 41.5g", "2.10g, 2.1g", "250 gram, 250g", "1L, 1000ml", "1 LTR, 1000ml", "1000ML, 1000ml",
                "500 ml, 500ml", "5 Litre, 5000ml", "110MM, 110mm", "6MTR, 6000mm", "15 cm, 150mm", "100 mg, 0.1g",
        })
        void sizesInAnyUnitOfTheirKind(String text, String size) {
            assertThat(NameMatch.tokens(text)).containsExactly(new Token(Kind.SIZE, size));
        }

        @ParameterizedTest(name = "{0} has no word")
        @CsvSource({"24x", "2F", "4PK", "60PC", "12 Pcs", "6 N", "10 NOS", "2 DZ", "3 dozen", "10 CS", "5 CTN", "6'S", "24×"})
        void packCountsAreNeverWords(String text) {
            assertThat(NameMatch.tokens(text)).isEmpty();
        }

        @ParameterizedTest(name = "{0} keeps only {1}")
        @CsvSource({"2 PKT, pkt", "4 pouch, pouch", "1 SACHET, sachet", "1 JAR, jar", "4 BAR, bar", "12 BOX, box"})
        void aPackWordAfterACountStaysAWord(String text, String word) {
            assertThat(NameMatch.tokens(text)).containsExactly(new Token(Kind.WORD, word));
        }

        @Test
        void priceAndHyphensAndRunsOfDigits() {
            assertThat(texts("MUNCH 5/- 8.9G 60X")).containsExactly("WORD:munch", "NUMBER:5", "SIZE:8.9g");
            assertThat(texts("MAGGI MASALA-AE-MAGIC 6G 600X")).containsExactly(
                    "WORD:maggi", "WORD:masala", "WORD:ae", "WORD:magic", "SIZE:6g");
            assertThat(texts("KIT KAT 2F MINI 24(12x2.1g) IN")).containsExactly(
                    "WORD:kit", "WORD:kat", "WORD:mini", "NUMBER:24", "SIZE:2.1g", "WORD:in");
            assertThat(texts("Rs.10 OFF")).containsExactly("WORD:rs", "NUMBER:10", "WORD:off");
        }

        @Test
        void hindiWordsKeepTheirVowelSigns() {
            assertThat(texts("आटा 5kg")).containsExactly("WORD:आटा", "SIZE:5000g");
            assertThat(texts("चीनी")).containsExactly("WORD:चीनी");
        }

        @Test
        void nothingToReadIsNoWords() {
            assertThat(NameMatch.tokens(null)).isEmpty();
            assertThat(NameMatch.tokens("  -- / ")).isEmpty();
        }
    }

    @Nested
    class OwnersCases {

        @Test
        void masalaAeMagicIsMaggiMasala_notTheNoodles() {
            Product noodles = p("Maggi", "5");
            Product masala = p("Maggi Masala", "5");
            Product sachet = p("Maggi Masala Sachet", "5");
            Result r = find("MAGGI MASALA-AE-MAGIC 6G 600X", "5", noodles, masala, sachet);
            assertThat(r.product()).isEqualTo(masala);
            assertThat(r.weak()).isFalse();
            assertThat(r.choices()).isEmpty();
            // The narrower one fits too: the service asks when the AI's short name says it.
            assertThat(r.fit()).containsExactlyInAnyOrder(noodles, masala);
        }

        @Test
        void maggiNoodlesStayMaggi() {
            Product noodles = p("Maggi", "5");
            Product masala = p("Maggi Masala", "5");
            assertThat(find("MAGGI 2MIN NOODLES 5/- 96X IN", "5", noodles, masala).product()).isEqualTo(noodles);
        }

        @Test
        void lactogenPro1IsTheFirmsLactogen1() {
            Product one = p("Lactogen 1", "460");
            Product two = p("Lactogen 2", "470");
            assertThat(find("LACTOGEN PRO1 BIB 24x400g INNW", "460", one, two).product()).isEqualTo(one);
            assertThat(find("LACTOGEN PRO2 BIB 24x400g INNW", "470", one, two).product()).isEqualTo(two);
        }

        @Test
        void stagesAtOneMrpAreToldApartByTheirNumber() {
            // GM Sausar's Lactogen 1 and 2 are both at 440.
            Product one = p("Lactogen 1", "440");
            Product two = p("Lactogen 2", "440");
            assertThat(find("LACTOGEN PRO 2 BIB 400G", "440", one, two).product()).isEqualTo(two);
            assertThat(find("LACTOGEN STG1 400G", "440", one, two).product()).isEqualTo(one);
            // A size's 1 is no stage: "1KG" isn't Lactogen 1.
            assertThat(find("LACTOGEN 2 1KG", "440", one, two).product()).isEqualTo(two);
            // Neither stage written: neither is the line's.
            assertThat(find("LACTOGEN BIB 400G", "440", one, two).product()).isNull();
        }

        @Test
        void kitKatAtTwoMrpsIsTwoProducts() {
            Product ten = p("Kit Kat", "10");
            Product fifty = p("Kit Kat", "50");
            assertThat(find("KIT KAT 2F MINI 24(12x2.1g) IN", "10", ten, fifty).product()).isEqualTo(ten);
            assertThat(find("KIT KAT 4F 41.5G 24X IN", "50", ten, fifty).product()).isEqualTo(fifty);
            assertThat(find("KIT KAT DESSERT DELIGHT 50G 24X", "50", ten, fifty).product()).isEqualTo(fifty);
        }

        @Test
        void cerelacsStageAndVariant() {
            Product wheatApple = p("Cerelac 1 Wheat Apple", "285");
            Product mv = p("Cerelac 3 MV", "300");
            assertThat(find("CERELAC WHEAT APPLE STG1 300G BIB", "285", wheatApple, mv).product()).isEqualTo(wheatApple);
            // "MV" isn't on the line: not the firm's Cerelac 3 MV, left to the owner.
            assertThat(find("CERELAC MULTIGRAIN DAL VEG STG3 300G", "300", wheatApple, mv).product()).isNull();
        }
    }

    @Nested
    class Rules {

        @Test
        void wordsRunTogetherEitherWay() {
            Product kitKat = p("Kit Kat", "10");
            assertThat(find("KITKAT 2F MINI", "10", kitKat).product()).isEqualTo(kitKat);
            Product milkybar = p("Milkybar", "10");
            assertThat(find("NESTLE MILKY BAR CHOO 10/-", "10", milkybar).product()).isEqualTo(milkybar);
            Product barOne = p("Bar One", "10");
            assertThat(find("BARONE 18G 40X", "10", barOne).product()).isEqualTo(barOne);
        }

        @Test
        void singularOrPluralIsOneWord() {
            Product noodles = p("Maggi Atta Noodles", "19");
            assertThat(find("MAGGI ATTA NOODLE 96G", "19", noodles).product()).isEqualTo(noodles);
            Product bar = p("Vim Bar", "10");
            assertThat(find("VIM BARS 10/-", "10", bar).product()).isEqualTo(bar);
        }

        @Test
        void aSizeInTheNameMustBeTheLinesInAnyUnit() {
            Product small = p("Maggi Atta Noodles 96g", "19");
            assertThat(find("MAGGI ATTA NOODLES 96 GM", "19", small).product()).isEqualTo(small);
            assertThat(find("MAGGI ATTA NOODLES 320G", "19", small).product()).isNull();
            Product oil = p("Fortune Oil 1L", "180");
            assertThat(find("FORTUNE SOYA OIL 1000ML POUCH", "180", oil).product()).isEqualTo(oil);
            assertThat(find("FORTUNE SOYA OIL 500ML POUCH", "180", oil).product()).isNull();
        }

        @Test
        void aCountIsNoStage() {
            Product two = p("Cerelac 2", "207");
            assertThat(find("CERELAC STG3 2 X 300G", "207", two).product()).isNull();
            assertThat(find("CERELAC STG2 300G", "207", two).product()).isEqualTo(two);
        }

        @Test
        void onlyAtTheLinesMrp() {
            Product ten = p("Kit Kat", "10");
            assertThat(find("KIT KAT 4F", "50", ten).product()).isNull();
            // A product with no MRP is matched by its name elsewhere, never by part of a line here.
            Product noMrp = p("Cerelac 1 Wheat", null);
            assertThat(find("CERELAC WHEAT APPLE STG1", "285", noMrp).product()).isNull();
        }

        @Test
        void aLineWithNoMrpOrNoNameFindsNone() {
            Product kitKat = p("Kit Kat", "10");
            assertThat(find("KIT KAT 2F", null, kitKat)).isEqualTo(Result.NONE);
            assertThat(find("KIT KAT 2F", "0", kitKat)).isEqualTo(Result.NONE);
            assertThat(find("  ", "10", kitKat)).isEqualTo(Result.NONE);
            assertThat(find(null, "10", kitKat)).isEqualTo(Result.NONE);
            assertThat(find("KIT KAT 2F", "10")).isEqualTo(Result.NONE);
        }

        @Test
        void mrpWrittenWithMorePlacesIsTheSame() {
            Product kitKat = p("Kit Kat", "10.00");
            assertThat(find("KIT KAT 2F", "10", kitKat).product()).isEqualTo(kitKat);
        }

        @Test
        void caseSpacesPunctuationAndOrderDontMatter() {
            Product cerelac = p("  wheat apple   CERELAC 1 ", "285");
            assertThat(find("cerelac-wheat/apple (stg 1)", "285", cerelac).product()).isEqualTo(cerelac);
            Product hotSweet = p("Maggi Hot & Sweet", "68");
            assertThat(find("MAGGI HOT&SWEET 200G", "68", hotSweet).product()).isEqualTo(hotSweet);
        }

        @Test
        void eachProductWordTakesItsOwnPlaceOnTheLine() {
            // "Masala Masala" needs the word twice.
            Product twice = p("Masala Masala", "10");
            assertThat(find("MASALA MIX 10/-", "10", twice).product()).isNull();
            assertThat(find("MASALA MASALA 10/-", "10", twice).product()).isEqualTo(twice);
        }

        @Test
        void theNameThatCoversTheOthersWins() {
            Product maggi = p("Maggi", "5");
            Product masala = p("Maggi Masala", "5");
            Product magic = p("Maggi Masala Magic", "5");
            assertThat(find("MAGGI MASALA-AE-MAGIC 6G", "5", maggi, masala, magic).product()).isEqualTo(magic);
        }

        @Test
        void twoThatCouldBeItAreTheOwnersToPick() {
            Product maggiMasala = p("Maggi Masala", "5");
            Product masalaMagic = p("Masala Magic", "5");
            Result r = find("MAGGI MASALA-AE-MAGIC 6G", "5", masalaMagic, maggiMasala);
            assertThat(r.product()).isNull();
            assertThat(r.choices()).containsExactly(maggiMasala, masalaMagic);
        }

        @Test
        void theSameNameTwiceIsTheOwnersToPick() {
            Product a = p("Kit Kat", "50");
            Product b = p("KIT KAT", "50");
            Result r = find("KIT KAT 4F", "50", a, b);
            assertThat(r.product()).isNull();
            assertThat(r.choices()).hasSize(2).contains(a, b);
        }

        @Test
        void aNarrowerOneIsNeverAChoice() {
            // Maggi is covered by both: only the two wider ones are offered.
            Product maggi = p("Maggi", "5");
            Product maggiMasala = p("Maggi Masala", "5");
            Product maggiMagic = p("Maggi Magic", "5");
            Result r = find("MAGGI MASALA-AE-MAGIC", "5", maggi, maggiMasala, maggiMagic);
            assertThat(r.choices()).containsExactly(maggiMagic, maggiMasala);
        }

        @Test
        void aProductCoveringLessThanHalfOfTheLineIsWeak() {
            // The firm has no "Maggi Masala": "Maggi" is only part of the seasoning's name, so it's checked.
            Product noodles = p("Maggi", "5");
            Result r = find("MAGGI MASALA-AE-MAGIC 6G 600X", "5", noodles);
            assertThat(r.product()).isEqualTo(noodles);
            assertThat(r.weak()).isTrue();
        }

        @Test
        void packingStageAndPrintWordsDontMakeItWeak() {
            assertThat(find("KIT KAT 2F MINI 24(12x2.1g) IN", "10", p("Kit Kat", "10")).weak()).isFalse();
            assertThat(find("MAGGI 2MIN MASALA 70G 96X IN", "14", p("Maggi", "14")).weak()).isFalse();
            assertThat(find("LACTOGEN PRO1 BIB 24x400g INNW", "460", p("Lactogen 1", "460")).weak()).isFalse();
            assertThat(find("NESCAFE CLASSIC JAR 50G", "210", p("Nescafe Classic", "210")).weak()).isFalse();
            assertThat(find("MILKMAID 400G TIN 48X", "150", p("Milkmaid", "150")).weak()).isFalse();
            assertThat(find("MUNCH 5/- 8.9G 60X", "5", p("Munch", "5")).weak()).isFalse();
        }

        @Test
        void hindiNames() {
            Product atta = p("आटा", "250");
            assertThat(find("आटा 5kg", "250", atta).product()).isEqualTo(atta);
            assertThat(find("मैदा 5kg", "250", atta).product()).isNull();
        }
    }

    /** GM Sausar's own 312 products (22 Nov 2026), as the firm names them. */
    @Nested
    class TheFirmsCatalogue {

        private final List<Product> catalogue = load();

        private List<Product> load() {
            List<Product> out = new ArrayList<>();
            try (BufferedReader in = new BufferedReader(new InputStreamReader(Objects.requireNonNull(
                    getClass().getResourceAsStream("/imports/names/gm-catalogue.csv")), StandardCharsets.UTF_8))) {
                in.readLine(); // Name,Unit,Category,MRP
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

        @Test
        void everyProductFindsItselfOnABillLine_neverAnotherAlone() {
            // Each product's name as a distributor prints it: upper case, with a pack count, a size and a print code.
            List<String> wrong = new ArrayList<>();
            int found = 0;
            for (Product own : catalogue) {
                if (own.mrp() == null) continue;
                String line = own.name().toUpperCase() + " 24X 999G IN";
                Result r = NameMatch.find(line, own.mrp(), catalogue);
                if (r.product() == own || r.choices().contains(own)) found++;
                else wrong.add(own.name() + " @" + own.mrp() + " -> " + (r.product() != null ? r.product().name() : r.choices()));
            }
            assertThat(wrong).as("lines that didn't find their own product").isEmpty();
            assertThat(found).isEqualTo(catalogue.stream().filter(c -> c.mrp() != null).count());
        }

        @Test
        void aProductsExactNameIsNeverWeak() {
            List<String> weak = new ArrayList<>();
            for (Product own : catalogue) {
                if (own.mrp() == null) continue;
                Result r = NameMatch.find(own.name().toUpperCase() + " 24X IN", own.mrp(), catalogue);
                if (r.product() == own && r.weak()) weak.add(own.name());
            }
            assertThat(weak).isEmpty();
        }

        @Test
        void theFirmsMaggiLines() {
            Product maggiMasala = named("Maggi Masala", "5");
            Product maggi = named("Maggi", "5");
            assertThat(NameMatch.find("MAGGI MASALA-AE-MAGIC 6G 600X", new BigDecimal("5"), catalogue).product()).isEqualTo(maggiMasala);
            assertThat(NameMatch.find("MAGGI 2MIN NOODLES 5/- 96X IN", new BigDecimal("5"), catalogue).product()).isEqualTo(maggi);
            assertThat(NameMatch.find("MAGGI KETCHUP PICHKOO 90G", new BigDecimal("15"), catalogue).product())
                    .isEqualTo(named("Maggi Ketchup Pichkoo", "15"));
        }

        @Test
        void aLineAtAnMrpNoProductHasFindsNone() {
            assertThat(NameMatch.find("MAGGI 2MIN MASALA 70G 96X IN", new BigDecimal("14"), catalogue)).isEqualTo(Result.NONE);
        }

        private Product named(String name, String mrp) {
            return catalogue.stream().filter(c -> c.name().equals(name) && c.mrp() != null
                    && c.mrp().compareTo(new BigDecimal(mrp)) == 0).findFirst().orElseThrow();
        }
    }
}
