package com.server.service;

import com.server.dto.importer.ImportParty;
import com.server.dto.importer.ImportPreview;
import com.server.dto.importer.ImportProblem;
import com.server.dto.importer.ImportProduct;
import com.server.dto.importer.ImportStock;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Random;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Reading a Tally masters export the way real ones come: UTF-16 with a byte-order mark,
 * "&#4;" markers, an undeclared UDF: prefix, a bare "&", a broken record and a cut-off end.
 * A bad record is reported and skipped; the rest of the file is always read.
 */
class TallyXmlReaderTest {

    private static BigDecimal q(String quantity) {
        return new BigDecimal(quantity);
    }

    private final TallyXmlReader reader = new TallyXmlReader();

    static String fixture() throws IOException {
        try (InputStream in = TallyXmlReaderTest.class.getResourceAsStream("/imports/tally-masters.xml")) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    /** The text as Tally writes it: UTF-16 little-endian with a byte-order mark. */
    static byte[] utf16le(String text) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(0xFF);
        out.write(0xFE);
        out.writeBytes(text.getBytes(StandardCharsets.UTF_16LE));
        return out.toByteArray();
    }

    private static ImportParty party(List<ImportParty> list, String name) {
        return list.stream().filter(p -> p.name().equals(name)).findFirst().orElseThrow(() -> new AssertionError(name + " not read"));
    }

    private static ImportProduct product(ImportPreview p, String name) {
        return p.products().stream().filter(x -> x.name().equals(name)).findFirst().orElseThrow(() -> new AssertionError(name + " not read"));
    }

    private static boolean has(List<ImportProblem> problems, String whereStart, String messagePart) {
        return problems.stream().anyMatch(p -> p.where().startsWith(whereStart) && p.message().contains(messagePart));
    }

    @Test
    void aUtf16Export_isReadInFull() throws Exception {
        ImportPreview p = reader.read(utf16le(fixture()), "Master.xml");

        assertThat(p.customers()).extracting(ImportParty::name)
                .containsExactly("Sharma Kirana Store", "Verma & Sons", "Advance Paid Traders", "Gupta Bros & Co");
        ImportParty sharma = party(p.customers(), "Sharma Kirana Store");
        assertThat(sharma.phone()).isEqualTo("9876543210");
        assertThat(sharma.openingDue()).isEqualByComparingTo("10000.00");
        assertThat(sharma.city()).isEqualTo("Indore"); // the latest dated address
        assertThat(sharma.notes()).contains("Shop 4, Siyaganj Main Road", "Madhya Pradesh 452007", "GSTIN: 23ABCDE1234F1Z5");

        ImportParty verma = party(p.customers(), "Verma & Sons"); // a sub-group of Sundry Debtors
        assertThat(verma.openingDue()).isEqualByComparingTo("1250.50");
        assertThat(verma.phone()).isNull();
        assertThat(verma.city()).isEqualTo("Dewas");
        assertThat(has(p.problems(), "Ledger 'Verma & Sons'", "isn't a 10-digit mobile")).isTrue();

        assertThat(party(p.customers(), "Advance Paid Traders").openingDue()).isEqualByComparingTo("0");
        assertThat(has(p.problems(), "Ledger 'Advance Paid Traders'", "advance of Rs 2,500")).isTrue();
        assertThat(party(p.customers(), "Gupta Bros & Co").openingDue()).isEqualByComparingTo("7500");

        // A renamed creditors group is found by Tally's reserved name.
        assertThat(p.suppliers()).extracting(ImportParty::name).containsExactly("Mahesh Salt Co");
        ImportParty mahesh = p.suppliers().get(0);
        assertThat(mahesh.openingDue()).isEqualByComparingTo("125000.00");
        assertThat(mahesh.gstin()).isEqualTo("27AAACM1234B1Z9");

        assertThat(p.ignored()).as("the bank ledger").isEqualTo(1);
        assertThat(has(p.problems(), "Ledger 'Broken Ledger'", "couldn't be read")).isTrue();
        assertThat(has(p.problems(), "Stock item 'Cut Off Item'", "no end")).isTrue();

        ImportProduct atta = product(p, "Aashirvaad Atta 10kg");
        assertThat(atta.category()).isEqualTo("Flour");
        assertThat(atta.unit()).isEqualTo("Bag");
        assertThat(atta.sellingPrice()).isEqualByComparingTo("430.00"); // the latest price list
        assertThat(atta.costPrice()).isEqualByComparingTo("265.50");
        assertThat(atta.stock()).containsExactly(new ImportStock(null, q("100")), new ImportStock("Godown 2", q("18")));

        ImportProduct haldi = product(p, "हल्दी पाउडर 1 किग्रा");
        // " 50.500 kg" is 50.5 kg: parts of a unit are kept (27 Oct 2026), with nothing to report.
        assertThat(haldi.stock()).containsExactly(new ImportStock(null, q("50.5")));
        assertThat(has(p.problems(), "Stock item 'हल्दी पाउडर 1 किग्रा'", "")).isFalse();
        assertThat(haldi.category()).as("Primary is no category").isNull();

        ImportProduct maggi = product(p, "Maggi Noodles");
        // "Box of 10 Nos" is kept and billed in boxes (29 Oct 2026).
        assertThat(maggi.unit()).isEqualTo("Box");
        assertThat(maggi.stock()).isEmpty();
        assertThat(maggi.sellingPrice()).isNull();
        assertThat(maggi.costPrice()).isEqualByComparingTo("110.00");
        assertThat(has(p.problems(), "Stock item 'Maggi Noodles'", "negative")).isTrue();

        assertThat(product(p, "Tata Salt 1kg").stock()).containsExactly(new ImportStock(null, q("1000")));
        assertThat(p.warehouses()).containsExactly("Godown 2");
        assertThat(p.source()).isEqualTo("Tally XML");
    }

    /**
     * A compound unit ("Box of 12 Nos") becomes the one of its two units Tally writes the stock in,
     * with no conversion (30 Oct 2026): "30 Nos" is 30 Nos and "10 Box" is 10 Box, and a rate is
     * kept in its own unit when that's the product's ("4.00/Nos" is 4 a Nos, "48.00/Box" 48 a Box).
     * A rate or a godown's stock in the other unit is left out with a note. Stock written in both
     * ("10-6 Box": 10 Box and 6 loose Nos) keeps the 10 Box, and the 6 Nos are left out with a note.
     */
    @Test
    void aCompoundUnit_isKeptInTheUnitItsStockIsWrittenIn_withNoConversion() throws Exception {
        String xml;
        try (InputStream in = TallyXmlReaderTest.class.getResourceAsStream("/imports/tally-compound-units.xml")) {
            xml = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
        ImportPreview p = reader.read(utf16le(xml), "Master.xml");

        // Simple Nos stock with a rate per Nos: 30 Nos at 4 a Nos. The cost per Box is left out.
        ImportProduct bourbon = product(p, "Bourbon");
        assertThat(bourbon.unit()).isEqualTo("Nos");
        assertThat(bourbon.stock()).containsExactly(new ImportStock(null, q("30")));
        assertThat(bourbon.sellingPrice()).isEqualByComparingTo("4.00");
        assertThat(bourbon.costPrice()).as("a rate per Box isn't a Nos's price").isNull();
        assertThat(has(p.problems(), "Stock item 'Bourbon'", "Its cost rate 40.00/Box is for one Box, but the item is kept "
                + "in Nos (its stock '30 Nos' is in Nos)")).isTrue();
        assertThat(p.problems()).filteredOn(pr -> pr.where().startsWith("Stock item 'Bourbon'")).hasSize(1);

        // Simple Box stock with a rate per Box: 10 Box at 48 a Box, nothing to report.
        ImportProduct monaco = product(p, "Monaco");
        assertThat(monaco.unit()).isEqualTo("Box");
        assertThat(monaco.stock()).containsExactly(new ImportStock(null, q("10")));
        assertThat(monaco.sellingPrice()).isEqualByComparingTo("48.00");
        assertThat(has(p.problems(), "Stock item 'Monaco'", "")).as("nothing to report").isFalse();

        ImportProduct hideAndSeek = product(p, "Hide and Seek");
        assertThat(hideAndSeek.unit()).isEqualTo("Carton");
        assertThat(hideAndSeek.stock()).containsExactly(new ImportStock(null, q("4")));
        assertThat(hideAndSeek.sellingPrice()).isEqualByComparingTo("900.00");
        assertThat(has(p.problems(), "Stock item 'Hide and Seek'", "")).as("nothing to report").isFalse();

        // Mixed quantities: the whole Box, the loose Nos left out (Tally gives no single-unit figure).
        ImportProduct parle = product(p, "Parle-G Biscuit");
        assertThat(parle.unit()).isEqualTo("Box");
        // Per godown: "8-6 Box" is 8 Box (6 Nos left out), "2 Box" is 2.
        assertThat(parle.stock()).containsExactly(new ImportStock(null, q("8")), new ImportStock("Godown 2", q("2")));
        assertThat(has(p.problems(), "Stock item 'Parle-G Biscuit'", "'8-6 Box' is 8 Box and 6 Nos")).isTrue();
        assertThat(has(p.problems(), "Stock item 'Parle-G Biscuit'", "the 6 loose Nos are left out")).isTrue();
        assertThat(parle.sellingPrice()).isEqualByComparingTo("600.00");
        // Stock in Box, cost list per Nos: the cost list is left out and the opening rate per Box is used.
        assertThat(parle.costPrice()).isEqualByComparingTo("540.00");
        assertThat(has(p.problems(), "Stock item 'Parle-G Biscuit'", "45.00/Nos is for one Nos, but the item is kept in Box "
                + "(its stock '10-6 Box' is in Box). Munim doesn't convert between units")).isTrue();

        ImportProduct marie = product(p, "Marie Gold");
        assertThat(marie.unit()).isEqualTo("Box");
        assertThat(marie.stock()).containsExactly(new ImportStock(null, q("10")));
        assertThat(has(p.problems(), "Stock item 'Marie Gold'", "the 6 loose Nos are left out")).isTrue();
        assertThat(marie.sellingPrice()).as("stock in Box: a rate per Nos isn't a Box's price").isNull();
        assertThat(has(p.problems(), "Stock item 'Marie Gold'", "selling rate 4.50/Nos is for one Nos")).isTrue();

        ImportProduct goodDay = product(p, "Good Day Cookies");
        assertThat(goodDay.unit()).isEqualTo("Box");
        assertThat(goodDay.stock()).containsExactly(new ImportStock(null, q("5")));
        assertThat(has(p.problems(), "Stock item 'Good Day Cookies'", "the 3 loose Pcs are left out")).isTrue();

        // Godowns in two units: the item's total ("2-6 Box") makes it Box; Godown 2's "6 Nos" is left out.
        ImportProduct krackjack = product(p, "Krackjack");
        assertThat(krackjack.unit()).isEqualTo("Box");
        assertThat(krackjack.stock()).containsExactly(new ImportStock(null, q("2")));
        assertThat(has(p.problems(), "Stock item 'Krackjack' in Godown 2", "Opening stock '6 Nos' is in Nos, but the item is "
                + "kept in Box (its stock '2-6 Box' is in Box). Munim doesn't convert between units, so it's left out.")).isTrue();

        // No stock: the rate's unit, 5 a Nos.
        ImportProduct oreo = product(p, "Oreo");
        assertThat(oreo.unit()).isEqualTo("Nos");
        assertThat(oreo.sellingPrice()).isEqualByComparingTo("5.00");
        assertThat(oreo.stock()).isEmpty();
        assertThat(has(p.problems(), "Stock item 'Oreo'", "")).as("nothing to report").isFalse();

        // A simple (not compound) unit is read as before.
        ImportProduct dal = product(p, "Toor Dal 30kg");
        assertThat(dal.unit()).isEqualTo("Bag");
        assertThat(dal.stock()).containsExactly(new ImportStock(null, q("12")));
        assertThat(dal.sellingPrice()).isEqualByComparingTo("3450.00");
        assertThat(dal.costPrice()).isEqualByComparingTo("3200.00");
        assertThat(has(p.problems(), "Stock item 'Toor Dal 30kg'", "")).as("nothing to report").isFalse();
    }

    @Test
    void compoundQuantities_readTheWayTallyWritesThem() {
        ImportValues.Compound box = ImportValues.compound("Box of 12 Nos");
        assertThat(TallyXmlReader.compoundQuantity(" 30 Nos", box)).isEqualTo(new TallyXmlReader.CompoundQuantity(q("30"), "Nos", BigDecimal.ZERO));
        assertThat(TallyXmlReader.compoundQuantity("10 box", box)).isEqualTo(new TallyXmlReader.CompoundQuantity(q("10"), "Box", BigDecimal.ZERO));
        assertThat(TallyXmlReader.compoundQuantity("10 Box of 12 Nos", box).unit()).isEqualTo("Box");
        assertThat(TallyXmlReader.compoundQuantity("10-6 Box", box)).isEqualTo(new TallyXmlReader.CompoundQuantity(q("10"), "Box", q("6")));
        assertThat(TallyXmlReader.compoundQuantity("10 Box 6 Nos", box)).isEqualTo(new TallyXmlReader.CompoundQuantity(q("10"), "Box", q("6")));
        assertThat(TallyXmlReader.compoundQuantity("1,200 Nos", box).quantity()).isEqualByComparingTo("1200");
        assertThat(TallyXmlReader.compoundQuantity("10", box).unit()).as("a bare number names no unit").isNull();
        assertThat(TallyXmlReader.compoundQuantity("n/a", box)).isNull();
        assertThat(box.named("box")).isEqualTo("Box");
        assertThat(box.named("Box of 12 Nos")).isEqualTo("Box");
        assertThat(box.named("NOS")).isEqualTo("Nos");
        assertThat(box.named("Pkt")).isNull();
        assertThat(ImportValues.rateUnit("4.00/Nos")).isEqualTo("Nos");
        assertThat(ImportValues.rateUnit("Rs. 45 / Pkt")).isEqualTo("Pkt");
        assertThat(ImportValues.rateUnit("45.00")).isNull();
    }

    @Test
    void utf8_andUtf16WithoutAMark_readTheSame() throws Exception {
        String text = fixture();
        ImportPreview utf8 = reader.read(text.getBytes(StandardCharsets.UTF_8), "Master.xml");
        ImportPreview le = reader.read(text.getBytes(StandardCharsets.UTF_16LE), "Master.xml");
        ImportPreview be = reader.read(text.getBytes(StandardCharsets.UTF_16BE), "Master.xml");
        for (ImportPreview p : List.of(utf8, le, be)) {
            assertThat(p.customers()).hasSize(4);
            assertThat(p.products()).hasSize(4);
            assertThat(product(p, "हल्दी पाउडर 1 किग्रा").unit()).isEqualTo("kg");
        }
    }

    @Test
    void rawControlCharacters_areDropped() throws Exception {
        String text = fixture().replace("&#4; Primary", "\u0004 Primary").replace("Mahesh Salt Co\"", "Mahesh\u0001 Salt Co\"");
        ImportPreview p = reader.read(utf16le(text), "Master.xml");
        assertThat(p.suppliers()).extracting(ImportParty::name).containsExactly("Mahesh Salt Co");
        assertThat(product(p, "Maggi Noodles").category()).isNull();
    }

    @Test
    void entityExpansion_isNeverDone() {
        String bomb = "<?xml version=\"1.0\"?><!DOCTYPE x [<!ENTITY a \"aaaaaaaaaa\"><!ENTITY b \"&a;&a;&a;&a;&a;&a;&a;&a;&a;&a;\">"
                + "<!ENTITY c \"&b;&b;&b;&b;&b;&b;&b;&b;&b;&b;\"><!ENTITY d \"&c;&c;&c;&c;&c;&c;&c;&c;&c;&c;\">]>"
                + "<ENVELOPE><LEDGER NAME=\"X\"><PARENT>Sundry Debtors</PARENT><ADDRESS.LIST><ADDRESS>&d;&d;&d;&d;</ADDRESS></ADDRESS.LIST></LEDGER>"
                + "<LEDGER NAME=\"Fine Traders\"><PARENT>Sundry Debtors</PARENT></LEDGER></ENVELOPE>";
        long started = System.nanoTime();
        ImportPreview p = reader.read(bomb.getBytes(StandardCharsets.UTF_8), "Master.xml");
        assertThat(System.nanoTime() - started).isLessThan(2_000_000_000L);
        assertThat(p.customers()).extracting(ImportParty::name).contains("Fine Traders");
        // Whether "X" is read or left out, its entities are never expanded.
        assertThat(p.customers()).allSatisfy(c -> assertThat(String.valueOf(c.notes())).doesNotContain("aaaaaaaaaa"));
    }

    @Test
    void notATallyExport_saysSo_andNeverThrows() {
        ImportPreview html = reader.read("<html><body>hello</body></html>".getBytes(StandardCharsets.UTF_8), "page.xml");
        assertThat(html.problems()).singleElement().satisfies(pr -> assertThat(pr.message()).contains("No Tally masters"));

        byte[] noise = new byte[200_000];
        new Random(7).nextBytes(noise);
        ImportPreview garbage = reader.read(noise, "Master.xml");
        assertThat(garbage.customers()).isEmpty();
        assertThat(garbage.problems()).isNotEmpty();
    }

    @Test
    void amountsAndQuantities_readTheWayExportsWriteThem() {
        assertThat(ImportValues.amount("-1,23,456.50").value()).isEqualByComparingTo("-123456.50");
        assertThat(ImportValues.amount("1234.50 Dr").debit()).isTrue();
        assertThat(ImportValues.amount("1,234.00 Cr").asDebit(true)).isEqualByComparingTo("-1234.00");
        assertThat(ImportValues.amount("(1,234.00)").value()).isEqualByComparingTo("-1234.00");
        assertThat(ImportValues.amount("₹ 1,234").value()).isEqualByComparingTo("1234");
        assertThat(ImportValues.amount("-$8500.00 @ ₹ 83/$ = -₹ 705500.00").value()).isEqualByComparingTo("-705500.00");
        assertThat(ImportValues.amount("999999999999999")).as("too large").isNull();
        assertThat(ImportValues.amount("n/a")).isNull();
        assertThat(ImportValues.number(" 50.500 kg")).isEqualByComparingTo("50.500");
        assertThat(ImportValues.rate("2.00/Nos")).isEqualByComparingTo("2.00");
        assertThat(ImportValues.cleanTally("\u0004 Not Applicable")).isNull();
        assertThat(ImportValues.mobile("+91 98765 43210")).isEqualTo("9876543210");
        List<ImportProblem> notes = new java.util.ArrayList<>();
        assertThat(TallyXmlReader.stockQuantity(new BigDecimal("2.5"), "kg", "x", notes)).isEqualByComparingTo("2.5");
        assertThat(TallyXmlReader.stockQuantity(new BigDecimal("50.500"), "kg", "x", notes)).isEqualTo(q("50.5"));
        assertThat(notes).as("nothing rounded, nothing to say").isEmpty();
        assertThat(TallyXmlReader.stockQuantity(new BigDecimal("1.23456"), "kg", "x", notes)).isEqualTo(q("1.235"));
        assertThat(notes).singleElement().satisfies(n -> assertThat(n.message()).contains("rounded to 1.235"));
    }
}
