package com.server.importing.rows;

import com.server.importing.ColumnMapping;
import com.server.importing.DocKind;
import com.server.importing.ImportRow;
import com.server.importing.ImportRow.Status;
import com.server.importing.ImportTarget;
import com.server.importing.InterpretedRows;
import com.server.importing.RawTable;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Stage 4 per target, on the edge cases (plan §4 Stage 4): the invoice-line check and cost, Dr/Cr
 * balances and advances, Indian amounts, names with digits kept whole, serials and HSN codes taken
 * off, unread rows never guessed, totals checked, repeats in one file, zero and negative
 * quantities, huge numbers bounded, and a fix read again.
 */
class RowInterpretersTest {

    private final LineRows lines = new LineRows();
    private final ProductRows products = new ProductRows();
    private final PartyRows parties = new PartyRows();
    private final DuesRows dues = new DuesRows();

    // ------------------------------------------------------------------ helpers

    /** A table from a fixture: "title:" lines are its titles, '#' lines comments, the rest tab-separated cells. */
    private static RawTable fixture(String name) throws Exception {
        String text = new ClassPathResource("imports/universal/rows/" + name).getContentAsString(StandardCharsets.UTF_8);
        List<String> titles = new ArrayList<>();
        List<List<String>> cells = new ArrayList<>();
        for (String line : text.split("\n")) {
            if (line.startsWith("#") || line.isEmpty()) continue;
            if (line.startsWith("title:")) titles.add(line.substring(6));
            else cells.add(Arrays.asList(line.split("\t", -1)));
        }
        return new RawTable(name, 1, cells, null, List.of(), titles);
    }

    private static RawTable table(String... rows) {
        List<List<String>> cells = new ArrayList<>();
        for (String r : rows) cells.add(Arrays.asList(r.split("\\|", -1)));
        return RawTable.of("test", cells);
    }

    /** {@link #table} as a PDF's text gives it: with cell positions. */
    private static RawTable pdf(String... rows) {
        RawTable t = table(rows);
        List<List<Float>> x = new ArrayList<>();
        for (List<String> r : t.cells()) {
            List<Float> xs = new ArrayList<>();
            for (int i = 0; i < r.size(); i++) xs.add(40f + 120f * i);
            x.add(xs);
        }
        return new RawTable("page", 1, t.cells(), x, List.of(), List.of());
    }

    /** Row 0 is the headings; each column's field, null for none. */
    private static ColumnMapping mapping(ImportTarget target, RawTable table, String... fields) {
        List<String> headings = table.cells().get(0);
        List<ColumnMapping.Column> columns = new ArrayList<>();
        for (int i = 0; i < fields.length; i++) {
            columns.add(new ColumnMapping.Column(i, i < headings.size() ? headings.get(i) : "", fields[i], 1.0, "test", null));
        }
        return new ColumnMapping(target, 0, 0, 1, 1, table.cells().size(), columns, 1.0, ColumnMapping.Level.OK,
                ColumnMapping.Source.DICTIONARY, null, List.of(), List.of());
    }

    private static ImportRow row(InterpretedRows read, String name) {
        return read.rows().stream().filter(r -> name.equals(r.values().get("name")) || name.equals(r.values().get("customer_name")))
                .findFirst().orElseThrow(() -> new AssertionError("no row " + name + " in " + read.rows()));
    }

    private static BigDecimal dec(Object o) {
        return (BigDecimal) o;
    }

    // ------------------------------------------------------------------ purchase lines

    @Test
    void tallyInvoice_costIsAmountOverQty_withTheDiscount_andTheTotalsAgree() throws Exception {
        RawTable t = fixture("tally-invoice.tsv");
        ColumnMapping m = mapping(ImportTarget.PURCHASE_LINES, t, "serial", "name", "hsn", "qty", "rate", null, "discount_percent", "amount");
        InterpretedRows read = lines.rows(t, m);

        ImportRow elbow = row(read, "PLASTO PVC ELBOW 110MM");
        assertThat(elbow.status()).isEqualTo(Status.OK);
        assertThat(dec(elbow.values().get("qty"))).isEqualByComparingTo("60");
        assertThat(elbow.values().get("unit")).isEqualTo("PC");
        assertThat(dec(elbow.values().get("rate"))).isEqualByComparingTo("105.00");
        assertThat(dec(elbow.values().get("discount_percent"))).isEqualByComparingTo("50");
        assertThat(dec(elbow.values().get("amount"))).isEqualByComparingTo("3150.00");
        assertThat(dec(elbow.values().get("cost_price"))).as("ELBOW 110MM 60 PC at 105 less 50%").isEqualByComparingTo("52.50");
        assertThat(elbow.notes()).contains("Cost = amount ÷ qty.");
        assertThat(elbow.values()).as("HSN and the serial are never kept").doesNotContainKeys("hsn", "serial");

        Map<String, String> costs = Map.of("PLASTO PVC TEE 110MM", "75.20", "PLASTO SWR NANHI TRAP 110X75MM", "82.55",
                "PLASTO SWR PLAIN TEE 110MM", "113.55", "PLASTO SWR PIPE 110MM (ISI)", "483.91", "PLASTO SWR PIPE 75MM (ISI)", "272.84");
        costs.forEach((name, cost) -> assertThat(dec(row(read, name).values().get("cost_price"))).as(name).isEqualByComparingTo(cost));
        assertThat(read.rows().stream().filter(r -> r.status() == Status.OK)).hasSize(10);
        // The unlabelled sum, CGST, SGST, round off and the Total row are left out, not products.
        assertThat(read.rows().stream().filter(r -> r.status() == Status.SKIPPED_TOTAL)).hasSize(5);
        assertThat(read.rows().stream().filter(r -> r.status() == Status.UNREAD)).isEmpty();
        assertThat(read.notes()).as("the lines add up to the invoice's sum").isEmpty();

        assertThat(read.header().party()).isEqualTo("GIRIRAJ SANITARY STORES");
        assertThat(read.header().invoiceNumber()).isEqualTo("4169");
        assertThat(read.header().date()).isEqualTo(LocalDate.of(2026, 11, 1));
        assertThat(read.header().linesTotal()).isEqualByComparingTo("36517.28");
        assertThat(read.header().total()).isEqualByComparingTo("43090.00");
    }

    @Test
    void aPriceWrittenWithTheName_isTheMrp_aSizeOrCountIsNot() {
        // 13 Nov 2026: the AI missed these on both providers; the name keeps them, so they're read here.
        assertThat(LineRows.priceInName("5 STAR 5/-")).isEqualByComparingTo("5");
        assertThat(LineRows.priceInName("PARLE-G RS 10")).isEqualByComparingTo("10");
        assertThat(LineRows.priceInName("MAGGI ₹14")).isEqualByComparingTo("14");
        assertThat(LineRows.priceInName("DAIRY MILK MRP 20")).isEqualByComparingTo("20");
        assertThat(LineRows.priceInName("LAYS (MRP-20)")).isEqualByComparingTo("20");
        assertThat(LineRows.priceInName("Clinic Plus Rs.2 Sachet")).isEqualByComparingTo("2");
        assertThat(LineRows.priceInName("Dettol Sabun Rs40")).isEqualByComparingTo("40");
        assertThat(LineRows.priceInName("FEVI KWIK BOX OF 12, MRP 10 EACH")).isEqualByComparingTo("10");
        assertThat(LineRows.priceInName("M.R.P. Rs. 12.50 Pen")).isEqualByComparingTo("12.50");
        assertThat(LineRows.priceInName("Biscuit Rs 10.")).isEqualByComparingTo("10");
        // Sizes, counts, model numbers and "@" (the rate on a bill): no MRP.
        for (String none : List.of("FEVICOL 50G", "PVC PIPE 110MM", "TATA SALT 1KG", "GODREJ NO.1 SOAP", "5 STAR",
                "BOX OF 12", "SURF EXCEL 1KG @140", "BARS 10", "", "Rs 5 / Rs 10 combo")) {
            assertThat(LineRows.priceInName(none)).as(none).isNull();
        }
    }

    @Test
    void anMrpEqualToTheRate_withNoDiscount_isAnEmptyCellReadAsTheRate_soNone() throws Exception {
        // A text PDF's empty MRP cell can come back as the rate beside it (13 Nov 2026: Philips, Godrej, Odonil).
        RawTable t = table("Item|Qty|MRP|Rate|Disc %|Amount", "Godrej No.1|72|30|30||2160", "Elbow|60|105|105|50|3150",
                "Colgate|36|58|49.30||1774.80", "Maggi Rs 14|10|12|12||120", "Fevicol|24|18|432||432", "Natraj|50|38|39.60||1980");
        InterpretedRows r = lines.rows(t, mapping(ImportTarget.PURCHASE_LINES, t, "name", "qty", "mrp", "rate", "discount_percent", "amount"));
        assertThat(row(r, "Godrej No.1").values()).as("MRP = rate, no discount").doesNotContainKey("mrp");
        assertThat(dec(row(r, "Elbow").values().get("mrp"))).as("with a discount the rate can be the MRP").isEqualByComparingTo("105");
        assertThat(dec(row(r, "Colgate").values().get("mrp"))).isEqualByComparingTo("58");
        assertThat(dec(row(r, "Maggi Rs 14").values().get("mrp"))).as("dropped, then the name's price").isEqualByComparingTo("14");
        // Columns shifted (the amount read as the rate, the rate as the MRP): an MRP at or below the cost is none.
        assertThat(dec(row(r, "Fevicol").values().get("cost_price"))).isEqualByComparingTo("18");
        assertThat(row(r, "Fevicol").values()).doesNotContainKey("mrp");
        assertThat(row(r, "Natraj").values()).as("an MRP below what the shop pays").doesNotContainKey("mrp");
    }

    @Test
    void theMrpIsOnlyAnMrpColumn_neverGuessedFromTheRate() throws Exception {
        // The DDS bill: Rate 105, Disc 50%, Amount 3,150 for 60 PC is cost 52.50, and no MRP: the bill
        // prints none, and it's never guessed from the rate (owner, 12 Nov 2026).
        RawTable t = fixture("tally-invoice.tsv");
        InterpretedRows read = lines.rows(t,
                mapping(ImportTarget.PURCHASE_LINES, t, "serial", "name", "hsn", "qty", "rate", null, "discount_percent", "amount"));
        ImportRow elbow = row(read, "PLASTO PVC ELBOW 110MM");
        assertThat(elbow.values()).doesNotContainKey("mrp");
        assertThat(dec(elbow.values().get("cost_price"))).isEqualByComparingTo("52.50");

        // A plain rate (Price/Unit, no discount) is the cost, never the MRP.
        RawTable plain = table("Item|Qty|Price/Unit|Amount", "Ashirvaad Atta 10kg|5|420|2100", "Tata Salt 1kg|10|26|260");
        InterpretedRows p = lines.rows(plain, mapping(ImportTarget.PURCHASE_LINES, plain, "name", "qty", "rate", "amount"));
        assertThat(row(p, "Ashirvaad Atta 10kg").values()).doesNotContainKey("mrp");
        assertThat(dec(row(p, "Ashirvaad Atta 10kg").values().get("cost_price"))).isEqualByComparingTo("420");

        // A discount the amount doesn't agree with: no MRP either.
        RawTable off = table("Item|Qty|Rate|Disc %|Amount", "Pipe|10|100|10|700");
        assertThat(lines.rows(off, mapping(ImportTarget.PURCHASE_LINES, off, "name", "qty", "rate", "discount_percent", "amount"))
                .rows().get(0).values()).doesNotContainKey("mrp");

        // The DDS PDF: Rate, per and Disc % run together in one cell the mapping leaves out, the qty too on some lines.
        RawTable dds = pdf("Sl|Description of Goods|Quantity|Rate|per Disc. %|Amount",
                "1|PLASTO PVC ELBOW 110MM|60 PC||105.00 PC 50 %|3,150.00",
                "9|PLASTO SWR PIPE 110MM (ISI)|||30 PC 1,222.00 PC 60.40 %|14,517.36");
        InterpretedRows d = lines.rows(dds, mapping(ImportTarget.PURCHASE_LINES, dds, "serial", "name", "qty", "rate", null, "amount"));
        assertThat(row(d, "PLASTO PVC ELBOW 110MM").values()).doesNotContainKey("mrp");
        assertThat(dec(row(d, "PLASTO PVC ELBOW 110MM").values().get("cost_price"))).isEqualByComparingTo("52.50");
        ImportRow pipe = row(d, "PLASTO SWR PIPE 110MM (ISI)");
        assertThat(pipe.status()).isEqualTo(Status.OK);
        assertThat(dec(pipe.values().get("qty"))).isEqualByComparingTo("30");
        assertThat(pipe.values()).doesNotContainKey("mrp");
        assertThat(dec(pipe.values().get("cost_price"))).isEqualByComparingTo("483.91");

        // An MRP column wins, whatever the rate.
        RawTable mrp = table("Item|Qty|M.R.P.|Rate|Disc %|Amount", "Elbow|60|120|105|50|3150", "Tee|2|₹ 99.50|80||160");
        InterpretedRows m = lines.rows(mrp, mapping(ImportTarget.PURCHASE_LINES, mrp, "name", "qty", "mrp", "rate", "discount_percent", "amount"));
        assertThat(dec(row(m, "Elbow").values().get("mrp"))).isEqualByComparingTo("120");
        assertThat(dec(row(m, "Tee").values().get("mrp"))).isEqualByComparingTo("99.50");
        assertThat(dec(row(m, "Tee").values().get("cost_price"))).isEqualByComparingTo("80");
    }

    @Test
    void anInvoiceOnTheProductsImport_isSuggestedAsAPurchase() throws Exception {
        RawTable t = fixture("tally-invoice.tsv");
        // The Products mapping has no Amount or Disc column: they're found among the cells.
        ColumnMapping m = mapping(ImportTarget.PRODUCTS, t, "serial", "name", "hsn", "qty", "sale_price", null, null, null);
        InterpretedRows read = products.rows(t, m);
        DocShapes.Shape shape = DocShapes.of(t, m, read);
        assertThat(shape.docKind()).isEqualTo(DocKind.INVOICE);
        assertThat(shape.suggestedTarget()).isEqualTo(ImportTarget.PURCHASE_LINES);
        assertThat(shape.supplier()).isEqualTo("GIRIRAJ SANITARY STORES");

        // A price list (no amounts, no supplier) stays what it is.
        RawTable list = table("Item|Unit|Rate", "Sugar|KG|44.00", "Tata Salt 1kg|PKT|26.00");
        ColumnMapping lm = mapping(ImportTarget.PRODUCTS, list, "name", "unit", "sale_price");
        DocShapes.Shape plain = DocShapes.of(list, lm, products.rows(list, lm));
        assertThat(plain.docKind()).isEqualTo(DocKind.PRICE_LIST);
        assertThat(plain.suggestedTarget()).isNull();
    }

    @Test
    void casesBilledAtAPiecesRate_areOk_withTheirPack() {
        // Shree Marketing (Nestlé), 14 Nov 2026: CS is cases, S.Rate a piece's, Gross Amt the line's.
        RawTable t = table("Product Name|MRP|CS|Unit|S.Rate|Gross Amt",
                "CERELAC STG1 Wheat Apple 24x300g WS IN|280|2|CS|244.65|11,743.20",
                "CERELAC STG1 Wheat BIB 24x300g WS IN|250|1|CS|218.44|5,242.56",
                "KIT KAT 2F MINI 24(12x2.1g) IN|10|6|CS|8.66|52,375.68",
                "KIT KAT 2F 38(24x2x8.25G)|50|168|EA|43.29|7,272.72",
                "MAGGI 2 MIN NDLs MSA 24x280G PR R2I|15|15|CS|52.42|18,871.20",
                "MAGGI 2-MIN Masala 420x35g|5|30|CS|4.45|56,070.00",
                "Odd Line 24x10g|20|2|CS|10.00|50.00",
                "No Amount 24x10g|20|2|CS|10.00|");
        InterpretedRows read = lines.rows(t, mapping(ImportTarget.PURCHASE_LINES, t, "name", "mrp", "qty", "unit", "rate", "amount"));

        // Since 15 Nov 2026 (owner) a line bought in cases is kept in pieces: 2 CS of 24 are 48 pieces at a
        // piece's cost, the case and its size kept on the line for the product (LineRows.inPieces).
        ImportRow cerelac = row(read, "CERELAC STG1 Wheat Apple 24x300g WS IN");
        assertThat(cerelac.status()).isEqualTo(Status.OK);
        assertThat(dec(cerelac.values().get(LineRows.CASE_SIZE))).isEqualByComparingTo("24");
        assertThat(cerelac.values().get(LineRows.CASE_UNIT)).isEqualTo("CS");
        assertThat(dec(cerelac.values().get("qty"))).as("in pieces").isEqualByComparingTo("48");
        assertThat(cerelac.values().get("unit")).isEqualTo(com.server.util.Units.DEFAULT);
        assertThat(dec(cerelac.values().get("cost_price"))).as("a piece's").isEqualByComparingTo("244.65");
        assertThat(dec(cerelac.values().get("rate"))).isEqualByComparingTo("244.65");
        assertThat(dec(cerelac.values().get("amount"))).isEqualByComparingTo("11743.20");
        assertThat(dec(cerelac.values().get("mrp"))).as("a piece's MRP, above a piece's cost").isEqualByComparingTo("280");
        assertThat(cerelac.notes()).contains("2 CS = 48 pieces (24 in 1 CS)");

        assertThat(dec(row(read, "CERELAC STG1 Wheat BIB 24x300g WS IN").values().get(LineRows.CASE_SIZE))).isEqualByComparingTo("24");
        assertThat(dec(row(read, "CERELAC STG1 Wheat BIB 24x300g WS IN").values().get("mrp"))).isEqualByComparingTo("250");
        // 1,008 to a case, its name "24(12x…)": 24 boxes, misread, of 42 (1,008 ÷ 24), so counted in boxes.
        ImportRow kitKatMini = row(read, "KIT KAT 2F MINI 24(12x2.1g) IN");
        assertThat(kitKatMini.status()).isEqualTo(Status.OK);
        assertThat(dec(kitKatMini.values().get("qty"))).isEqualByComparingTo("6048");
        assertThat(dec(kitKatMini.values().get(LineRows.CASE_SIZE))).isEqualByComparingTo("42");
        assertThat(kitKatMini.values().get(LineRows.CASE_UNIT)).isEqualTo("BOX");
        assertThat(dec(kitKatMini.values().get("mrp"))).isEqualByComparingTo("10");
        assertThat(dec(row(read, "MAGGI 2 MIN NDLs MSA 24x280G PR R2I").values().get(LineRows.CASE_SIZE))).isEqualByComparingTo("24");
        assertThat(dec(row(read, "MAGGI 2-MIN Masala 420x35g").values().get(LineRows.CASE_SIZE))).isEqualByComparingTo("420");
        assertThat(row(read, "MAGGI 2-MIN Masala 420x35g").status()).isEqualTo(Status.OK);

        // Pieces billed as pieces: unchanged.
        ImportRow kitKat = row(read, "KIT KAT 2F 38(24x2x8.25G)");
        assertThat(kitKat.status()).isEqualTo(Status.OK);
        assertThat(kitKat.values()).doesNotContainKey(LineRows.CASE_SIZE);
        assertThat(dec(kitKat.values().get("cost_price"))).isEqualByComparingTo("43.29");
        assertThat(dec(kitKat.values().get("mrp"))).isEqualByComparingTo("50");

        // 2 × 10 = 20 against 50: 2.5 times, no whole pack, still CHECK.
        ImportRow odd = row(read, "Odd Line 24x10g");
        assertThat(odd.status()).isEqualTo(Status.CHECK);
        assertThat(odd.values()).doesNotContainKey(LineRows.CASE_SIZE);
        // No amount: no pack invented.
        assertThat(row(read, "No Amount 24x10g").values()).doesNotContainKey(LineRows.CASE_SIZE);
        assertThat(dec(row(read, "No Amount 24x10g").values().get("cost_price"))).isEqualByComparingTo("10");

        assertThat(LineRows.pack(new BigDecimal("2"), new BigDecimal("244.65"), BigDecimal.ZERO, new BigDecimal("11743.20"), null))
                .as("a clean whole N alone is enough").isEqualTo(24);
        assertThat(LineRows.pack(new BigDecimal("2"), new BigDecimal("10"), BigDecimal.ZERO, new BigDecimal("50"), "24x10g")).isNull();
    }

    @Test
    void aQtyRateMismatchIsCheck_neverQuietlyFixed() {
        RawTable t = table("Item|Qty|Rate|Disc|Amount",
                "Cement Bag|10|380.00||3,600.00",
                "Wire 1.5mm|4 Roll|1,250.00|10%|4,500.00");
        InterpretedRows read = lines.rows(t, mapping(ImportTarget.PURCHASE_LINES, t, "name", "qty", "rate", "discount_percent", "amount"));
        ImportRow cement = row(read, "Cement Bag");
        assertThat(cement.status()).isEqualTo(Status.CHECK);
        assertThat(cement.notes()).anyMatch(n -> n.contains("10 × ₹380 = ₹3,800") && n.contains("₹3,600"));
        assertThat(dec(cement.values().get("rate"))).as("the rate as printed").isEqualByComparingTo("380.00");
        assertThat(dec(cement.values().get("amount"))).isEqualByComparingTo("3600.00");
        // 4 × 1250 less 10% = 4500: fine, cost 1125.
        ImportRow wire = row(read, "Wire 1.5mm");
        assertThat(wire.status()).isEqualTo(Status.OK);
        assertThat(wire.values().get("unit")).isEqualTo("ROLL");
        assertThat(dec(wire.values().get("cost_price"))).isEqualByComparingTo("1125.00");
    }

    @Test
    void noRate_costIsAmountOverQty_aFlatDiscountIsRecognised_andARoundingPaisaIsFine() {
        RawTable t = table("Item|Qty|Rate|Disc|Amount",
                "Putty 20kg|3|||1,950.00",
                "Primer 4L|2|900.00|100|1,700.00",
                "Brush 2in|3|33.33||100.00");
        InterpretedRows read = lines.rows(t, mapping(ImportTarget.PURCHASE_LINES, t, "name", "qty", "rate", "discount_percent", "amount"));
        assertThat(dec(row(read, "Putty 20kg").values().get("cost_price"))).isEqualByComparingTo("650.00");
        assertThat(row(read, "Putty 20kg").notes()).contains("Cost = amount ÷ qty.");
        ImportRow primer = row(read, "Primer 4L");
        assertThat(primer.status()).as("100 isn't a percentage below 100, but ₹100 off 1,800 is 1,700").isEqualTo(Status.OK);
        assertThat(dec(primer.values().get("cost_price"))).isEqualByComparingTo("850.00");
        assertThat(row(read, "Brush 2in").status()).as("99.99 vs 100.00: within ₹1").isEqualTo(Status.OK);
    }

    @Test
    void saleLines_unitPriceFromTheAmount_andTheCheck() {
        RawTable t = table("Item|Qty|Price|Amount", "Maggi 70g|12|14.00|168.00", "Surf 1kg|2||250.00", "Lux Soap|5|38.00|200.00");
        InterpretedRows read = lines.rows(t, mapping(ImportTarget.SALE_LINES, t, "name", "qty", "unit_price", "amount"));
        assertThat(row(read, "Maggi 70g").status()).isEqualTo(Status.OK);
        assertThat(dec(row(read, "Surf 1kg").values().get("unit_price"))).isEqualByComparingTo("125.00");
        assertThat(row(read, "Lux Soap").status()).isEqualTo(Status.CHECK);
        assertThat(row(read, "Maggi 70g").values()).doesNotContainKey("cost_price");
    }

    @Test
    void namesWithDigitsStayWhole_serialsAndHsnComeOff() {
        RawTable t = pdf("Item|Qty|Rate",
                "PLASTO SWR NANHI TRAP 110X75MM|5|165.10",
                "Parle-G ₹10 (48 pc)|2|430.00",
                "1. Good Day Cashew 75g|10|26.50",
                "12) Marie Gold 250g|10|35.00",
                "(3) Dairy Milk 50g|4|40.00",
                "BRASS BALL VALVE 15MM 84818030|12|250.00",
                "GATE VALVE 25MM HSN: 8481|8|480.00",
                "2.5 kg Sugar Pack|3|110.00",
                "Fevicol SH 1000|2|95.00");
        InterpretedRows read = lines.rows(t, mapping(ImportTarget.PURCHASE_LINES, t, "name", "qty", "rate"));
        List<String> names = read.rows().stream().map(r -> (String) r.values().get("name")).toList();
        assertThat(names).containsExactly("PLASTO SWR NANHI TRAP 110X75MM", "Parle-G ₹10 (48 pc)", "Good Day Cashew 75g",
                "Marie Gold 250g", "Dairy Milk 50g", "BRASS BALL VALVE 15MM", "GATE VALVE 25MM", "2.5 kg Sugar Pack",
                "Fevicol SH 1000");
        assertThat(row(read, "BRASS BALL VALVE 15MM").notes()).contains("HSN code taken off the name.");
    }

    /**
     * A trailing number is cut only from a PDF's goods (where a column can be glued to the name):
     * never from a spreadsheet's or CSV's own cell, never from a party's or a due's name (Task B saw
     * "Refuse me 10628730" saved as "Refuse me", 3 Nov 2026).
     */
    @Test
    void aTrailingNumberIsNeverCut_fromPartiesDues_orASpreadsheetsOwnCell() {
        RawTable csv = table("Item|Qty|Rate", "Shop Sign 12345678|1|500.00", "Bearing 123456|2|80.00", "GATE VALVE 25MM HSN 8481|8|480.00");
        InterpretedRows goods = lines.rows(csv, mapping(ImportTarget.PURCHASE_LINES, csv, "name", "qty", "rate"));
        assertThat(goods.rows()).extracting(r -> (String) r.values().get("name"))
                .containsExactly("Shop Sign 12345678", "Bearing 123456", "GATE VALVE 25MM");
        InterpretedRows prods = products.rows(csv, mapping(ImportTarget.PRODUCTS, csv, "name", "qty", "sale_price"));
        assertThat(prods.rows().get(0).values()).containsEntry("name", "Shop Sign 12345678");

        for (RawTable t : List.of(table("Name|Balance", "Refuse me 10628730|100 Dr", "Shop 123456|50", "Mehta HSN 8481|10"),
                pdf("Name|Balance", "Refuse me 10628730|100 Dr", "Shop 123456|50", "Mehta HSN 8481|10"))) {
            InterpretedRows p = parties.rows(t, mapping(ImportTarget.CUSTOMERS, t, "name", "balance"));
            assertThat(p.rows()).extracting(r -> (String) r.values().get("name"))
                    .containsExactly("Refuse me 10628730", "Shop 123456", "Mehta HSN 8481");
            InterpretedRows d = dues.rows(t, mapping(ImportTarget.DUES, t, "customer_name", "amount"));
            assertThat(d.rows()).extracting(r -> (String) r.values().get("customer_name"))
                    .containsExactly("Refuse me 10628730", "Shop 123456", "Mehta HSN 8481");
        }
    }

    @Test
    void aMissingName_oraQtyThatCantBeRead_isUnread_withItsRawCells() {
        RawTable t = table("Item|Qty|Rate|Amount",
                "|60|105.00|6,300.00",
                "Elbow 75MM|six|52.70|316.20",
                "Elbow 63MM|12-13|30.50|366.00",
                "Coupler 63MM|6 x 10|30.50|1,830.00",
                "Tee 110MM|5|abc|",
                "Bas?ati Rice|2|90.00|180.00");
        InterpretedRows read = lines.rows(t, mapping(ImportTarget.PURCHASE_LINES, t, "name", "qty", "rate", "amount"));
        assertThat(read.rows()).extracting(ImportRow::status).containsExactly(Status.UNREAD, Status.UNREAD, Status.UNREAD,
                Status.UNREAD, Status.UNREAD, Status.UNREAD);
        assertThat(read.rows().get(0).notes()).contains("No name.");
        assertThat(read.rows().get(0).raw()).containsExactly("", "60", "105.00", "6,300.00");
        assertThat(read.rows().get(1).notes()).contains("The quantity 'six' couldn't be read.");
        assertThat(read.rows().get(1).values()).as("never guessed").doesNotContainKeys("qty", "cost_price");
        assertThat(read.rows().get(4).notes()).anyMatch(n -> n.contains("rate 'abc'"));
        assertThat(read.rows().get(5).notes()).contains("Part of the name couldn't be read.");
    }

    @Test
    void zeroOrNegativeQuantities_andNoQuantity() {
        RawTable t = table("Item|Qty|Rate", "Return Elbow|-5|105.00", "Free Sample|0|0", "Valve|(2)|480.00", "Tape||12.00");
        InterpretedRows read = lines.rows(t, mapping(ImportTarget.PURCHASE_LINES, t, "name", "qty", "rate"));
        assertThat(row(read, "Return Elbow").status()).isEqualTo(Status.UNREAD);
        assertThat(row(read, "Return Elbow").notes()).anyMatch(n -> n.contains("must be more than 0"));
        assertThat(row(read, "Free Sample").status()).isEqualTo(Status.UNREAD);
        assertThat(row(read, "Valve").status()).as("a bracketed qty is negative").isEqualTo(Status.UNREAD);
        ImportRow tape = row(read, "Tape");
        assertThat(tape.status()).isEqualTo(Status.CHECK);
        assertThat(dec(tape.values().get("qty"))).isEqualByComparingTo("1");
        assertThat(tape.notes()).contains("No quantity: taken as 1.");

        // Products: stock below 0 starts at 0 (CHECK); 0 is fine.
        RawTable p = table("Item|Stock", "Elbow|-12", "Tee|0");
        InterpretedRows pr = products.rows(p, mapping(ImportTarget.PRODUCTS, p, "name", "qty"));
        assertThat(row(pr, "Elbow").status()).isEqualTo(Status.CHECK);
        assertThat(dec(row(pr, "Elbow").values().get("qty"))).isEqualByComparingTo("0");
        assertThat(row(pr, "Tee").status()).isEqualTo(Status.OK);
    }

    @Test
    void hugeNumbersAreBounded() {
        RawTable t = table("Item|Qty|Rate|Amount",
                "Gold Bar|1|1,00,00,00,000.00|1,00,00,00,000.00",
                "Sand|20000000|1.00|20000000.00",
                "Cement|10|1e9|",
                "Long|1|" + "9".repeat(60) + "|");
        InterpretedRows read = lines.rows(t, mapping(ImportTarget.PURCHASE_LINES, t, "name", "qty", "rate", "amount"));
        assertThat(row(read, "Gold Bar").status()).as("above ₹9,99,99,999.99 a line").isEqualTo(Status.UNREAD);
        assertThat(row(read, "Sand").status()).as("above 1 crore a line").isEqualTo(Status.UNREAD);
        assertThat(row(read, "Cement").status()).isEqualTo(Status.UNREAD);
        assertThat(row(read, "Long").status()).isEqualTo(Status.UNREAD);

        RawTable p = table("Item|Stock|Sale Price", "Sand|200000000|1.00", "Gravel|5|99999999999999");
        InterpretedRows pr = products.rows(p, mapping(ImportTarget.PRODUCTS, p, "name", "qty", "sale_price"));
        assertThat(row(pr, "Sand").status()).isEqualTo(Status.UNREAD);
        assertThat(row(pr, "Gravel").status()).isEqualTo(Status.UNREAD);
    }

    @Test
    void aTotalsMismatchIsFlagged() {
        RawTable t = new RawTable("bill", 0, List.of(
                List.of("Item", "Qty", "Rate", "Amount"),
                List.of("Elbow", "10", "50.00", "500.00"),
                List.of("Tee", "4", "75.00", "300.00"),
                List.of("Total", "", "", "1,100.00")), null, List.of(), List.of("M/s Shree Traders"));
        InterpretedRows read = lines.rows(t, mapping(ImportTarget.PURCHASE_LINES, t, "name", "qty", "rate", "amount"));
        assertThat(read.notes()).singleElement().asString().contains("₹800").contains("₹1,100");
        assertThat(read.header().party()).isEqualTo("Shree Traders");
        assertThat(read.header().linesTotal()).isEqualByComparingTo("800.00");

        // A grand total after taxes and freight agrees once they're counted.
        RawTable g = table("Item|Qty|Rate|Amount", "Elbow|10|50.00|500.00", "Tee|4|75.00|300.00",
                "Freight|||40.00", "IGST 18%|||151.20", "Grand Total|||991.20");
        assertThat(lines.rows(g, mapping(ImportTarget.PURCHASE_LINES, g, "name", "qty", "rate", "amount")).notes()).isEmpty();
    }

    @Test
    void duplicateLinesInOneFile() {
        RawTable t = table("Item|Qty|Rate|Amount", "Elbow|10|50.00|500.00", "Tee|4|75.00|300.00", "Elbow|10|50.00|500.00",
                "Elbow|5|50.00|250.00");
        InterpretedRows read = lines.rows(t, mapping(ImportTarget.PURCHASE_LINES, t, "name", "qty", "rate", "amount"));
        assertThat(read.rows()).extracting(ImportRow::status).containsExactly(Status.OK, Status.OK, Status.CHECK, Status.OK);
        assertThat(read.rows().get(2).notes()).anyMatch(n -> n.contains("same line as row 2"));

        // Products: the same item in another godown is its stock there; in the same one, CHECK.
        RawTable p = table("Item|Godown|Stock", "Elbow|Main Store|10", "Elbow|Godown 2|4", "Elbow|Godown 2|4", "Tee||3");
        InterpretedRows pr = products.rows(p, mapping(ImportTarget.PRODUCTS, p, "name", "godown", "qty"));
        assertThat(pr.rows()).extracting(ImportRow::status).containsExactly(Status.OK, Status.OK, Status.CHECK, Status.OK);
        assertThat(pr.rows().get(0).values()).as("the main store is the default godown").doesNotContainKey("godown");
    }

    // ------------------------------------------------------------------ products

    @Test
    void products_unitsInTheQtyCell_compoundUnits_mrpNeverCost_andHeadings() {
        RawTable t = table("Item|Unit|Stock|MRP|Rate|Purchase Rate",
                "BISCUITS|||||",
                "Parle-G ₹10 (48 pc)||60 PC|480|430.00|405.00",
                "Nails 2in|Box of 12 Nos|30 Nos|||4.00/Nos",
                "Screws 1in|Box of 100 Nos|10-6 Box||48.00/Box|2.00/Nos",
                "Haldi 500g|Pkt|२५|120|₹ 98/-|",
                "Atta|Bag|12|0|0|");
        ColumnMapping m = mapping(ImportTarget.PRODUCTS, t, "name", "unit", "qty", "mrp", "sale_price", "cost_price");
        InterpretedRows read = products.rows(t, m);
        assertThat(read.rows().get(0).status()).as("a heading in a grouped list").isEqualTo(Status.SKIPPED_TOTAL);
        ImportRow parle = row(read, "Parle-G ₹10 (48 pc)");
        assertThat(parle.values()).containsEntry("unit", "PC");
        assertThat(dec(parle.values().get("mrp"))).as("kept as the product's MRP (6 Nov 2026)").isEqualByComparingTo("480");
        assertThat(dec(parle.values().get("qty"))).isEqualByComparingTo("60");
        assertThat(dec(parle.values().get("cost_price"))).as("the purchase rate, never the MRP").isEqualByComparingTo("405.00");
        ImportRow nails = row(read, "Nails 2in");
        assertThat(nails.values().get("unit")).isEqualTo("Nos");
        assertThat(dec(nails.values().get("qty"))).isEqualByComparingTo("30");
        assertThat(dec(nails.values().get("cost_price"))).isEqualByComparingTo("4.00");
        ImportRow screws = row(read, "Screws 1in");
        assertThat(screws.values().get("unit")).isEqualTo("Box");
        assertThat(dec(screws.values().get("qty"))).isEqualByComparingTo("10");
        assertThat(screws.values()).as("a rate per the other unit is left out").doesNotContainKey("cost_price");
        assertThat(dec(screws.values().get("sale_price"))).isEqualByComparingTo("48.00");
        assertThat(screws.notes()).anyMatch(n -> n.contains("loose Nos are left out"));
        ImportRow haldi = row(read, "Haldi 500g");
        assertThat(dec(haldi.values().get("qty"))).as("Devanagari digits").isEqualByComparingTo("25");
        assertThat(dec(haldi.values().get("sale_price"))).isEqualByComparingTo("98.00");
        assertThat(row(read, "Atta").values()).as("a price of 0 is no price").doesNotContainKeys("sale_price");
    }

    // ------------------------------------------------------------------ parties

    @Test
    void busyAccountList_drCr_advance_groups_billWise_andIndianAmounts() throws Exception {
        RawTable t = fixture("busy-account-list.tsv");
        InterpretedRows read = parties.rows(t, mapping(ImportTarget.CUSTOMERS, t, "name", "mobile", "city", "gstin", "balance", "dr_cr"));

        ImportRow sharma = row(read, "Sharma Kirana Store");
        assertThat(sharma.status()).isEqualTo(Status.OK);
        assertThat(sharma.values()).containsEntry("mobile", "9000011223").containsEntry("group", "Sundry Debtors");
        assertThat(dec(sharma.values().get("balance"))).as("12,450 + 550 (bill-wise)").isEqualByComparingTo("13000.00");
        assertThat(read.rows().stream().filter(r -> r.notes().stream().anyMatch(n -> n.contains("same account as row")))).hasSize(1);

        ImportRow gupta = row(read, "Gupta General Stores");
        assertThat(gupta.values()).containsEntry("gstin", "27AAPFU0939F1ZV");
        ImportRow patel = row(read, "M/s Patel Traders");
        assertThat(dec(patel.values().get("balance"))).as("Cr on a customer: an advance").isEqualByComparingTo("0");
        assertThat(patel.notes()).anyMatch(n -> n.contains("advance of ₹1,500"));
        ImportRow rajesh = row(read, "Rajesh Provision");
        assertThat(rajesh.status()).isEqualTo(Status.CHECK);
        assertThat(rajesh.values()).doesNotContainKey("mobile");
        assertThat(dec(rajesh.values().get("balance"))).isEqualByComparingTo("8760.50");
        ImportRow ram = row(read, "श्री राम किराना");
        assertThat(ram.values()).containsEntry("mobile", "8000098930");
        assertThat(dec(ram.values().get("balance"))).as("२,१००.०० Dr").isEqualByComparingTo("2100.00");
        ImportRow verma = row(read, "Verma Medical");
        assertThat(verma.status()).as("a balance that can't be read").isEqualTo(Status.UNREAD);
        assertThat(verma.notes()).anyMatch(n -> n.contains("isn't a valid GSTIN"));
        assertThat(read.rows().stream().anyMatch(r -> "State Bank of India".equals(r.values().get("name")) && r.status() != Status.SKIPPED_TOTAL))
                .as("a bank account isn't a customer").isFalse();
        // Group headings, the repeated heading, the bank and the Total are left out.
        assertThat(read.rows().stream().filter(r -> r.notes().contains(RowFilters.Kind.HEADING.note()))).hasSize(1);
        assertThat(read.rows().stream().filter(r -> r.notes().contains(RowFilters.Kind.TOTAL.note()))).hasSize(1);

        // The same list on the Suppliers import: Dr is an advance paid to a supplier, Cr what's owed.
        InterpretedRows asSuppliers = parties.rows(t, mapping(ImportTarget.SUPPLIERS, t, "name", "mobile", "city", "gstin", "balance", "dr_cr"));
        assertThat(dec(row(asSuppliers, "M/s Patel Traders").values().get("balance"))).isEqualByComparingTo("1500.00");
        assertThat(dec(row(asSuppliers, "Gupta General Stores").values().get("balance"))).isEqualByComparingTo("0");
        assertThat(row(asSuppliers, "Gupta General Stores").status()).as("in Sundry Debtors").isEqualTo(Status.CHECK);
    }

    @Test
    void balancesFromDebitAndCreditColumns_orWithTheSideInTheCell() {
        RawTable t = table("Name|Debit|Credit", "Anil|5,000.00|1,000.00", "Sunil||750.00");
        InterpretedRows read = parties.rows(t, mapping(ImportTarget.CUSTOMERS, t, "name", "debit", "credit"));
        assertThat(dec(row(read, "Anil").values().get("balance"))).isEqualByComparingTo("4000.00");
        assertThat(dec(row(read, "Sunil").values().get("balance"))).isEqualByComparingTo("0");

        RawTable c = table("Name|Closing Balance", "Anil|1,25,000.50 Dr", "Sunil|(2,000.00)", "Ravi|Rs. 3,400 Cr", "Mohan|1.5 lakh");
        InterpretedRows cr = parties.rows(c, mapping(ImportTarget.CUSTOMERS, c, "name", "balance"));
        assertThat(dec(row(cr, "Anil").values().get("balance"))).isEqualByComparingTo("125000.50");
        assertThat(dec(row(cr, "Sunil").values().get("balance"))).as("a bracketed balance is an advance").isEqualByComparingTo("0");
        assertThat(dec(row(cr, "Ravi").values().get("balance"))).isEqualByComparingTo("0");
        assertThat(dec(row(cr, "Mohan").values().get("balance"))).isEqualByComparingTo("150000.00");
    }

    @Test
    void twoPeopleOfOneName_areNotAddedTogether() {
        RawTable t = table("Name|Mobile|Balance", "Ramesh|9000000001|100", "Ramesh|9000000002|200");
        InterpretedRows read = parties.rows(t, mapping(ImportTarget.CUSTOMERS, t, "name", "mobile", "balance"));
        assertThat(read.rows()).extracting(ImportRow::status).containsExactly(Status.OK, Status.CHECK);
        assertThat(dec(read.rows().get(0).values().get("balance"))).isEqualByComparingTo("100");
    }

    /**
     * A PDF line read without column gaps comes as one cell (Task D's integration run, 3 Nov 2026):
     * the serial, mobile, city, GSTIN and balance that can be told apart are taken out of the name;
     * what can't be told apart is left in; a reader that already split the row is left alone.
     */
    @Test
    void aGluedPartyCell_isSplit_onlyWhereItCantBeAName() {
        RawTable t = table("Party",
                "1 Ganesh Traders 9000054321",
                "2 Shree Ram Kirana 90000 12345 Indore 12,450.00 Dr",
                "3 Patel Traders 27AAPFU0939F1ZV 8,760.50 Cr",
                "4 Joshi Bros +91 70000-11122",
                "7 Star Traders",
                "Sector 9 Hardware",
                "Mehta Agencies 9000033333 Indore MP 452001",
                "15 9000044444");
        InterpretedRows read = parties.rows(t, mapping(ImportTarget.CUSTOMERS, t, "name"));
        List<ImportRow> r = read.rows();
        assertThat(r.get(0).values()).containsEntry("name", "Ganesh Traders").containsEntry("mobile", "9000054321");
        assertThat(r.get(0).notes()).anyMatch(n -> n.contains("mobile taken out"));
        assertThat(r.get(1).values()).containsEntry("name", "Shree Ram Kirana").containsEntry("mobile", "9000012345")
                .containsEntry("city", "Indore");
        assertThat(dec(r.get(1).values().get("balance"))).isEqualByComparingTo("12450.00");
        assertThat(r.get(2).values()).containsEntry("name", "Patel Traders").containsEntry("gstin", "27AAPFU0939F1ZV");
        assertThat(dec(r.get(2).values().get("balance"))).as("Cr on a customer: an advance").isEqualByComparingTo("0");
        assertThat(r.get(3).values()).containsEntry("name", "Joshi Bros").containsEntry("mobile", "7000011122");
        assertThat(r.get(4).values()).as("nothing glued: the 7 is the name's").containsEntry("name", "7 Star Traders");
        assertThat(r.get(5).values()).containsEntry("name", "Sector 9 Hardware");
        assertThat(r.get(6).values()).as("what follows the mobile isn't only a city: left as it was")
                .containsEntry("name", "Mehta Agencies 9000033333 Indore MP 452001").doesNotContainKey("mobile");
        assertThat(r.get(7).values()).as("no name would be left").containsEntry("name", "15 9000044444").doesNotContainKey("mobile");
        assertThat(r.get(7).status()).isEqualTo(Status.CHECK);

        // Split by the reader already: nothing moves; a mobile column keeps its own number.
        RawTable split = table("Party|Mobile|City", "Ganesh Traders|9000054321|Indore", "Ravi 9000099999|9000011111|Dewas");
        InterpretedRows sr = parties.rows(split, mapping(ImportTarget.SUPPLIERS, split, "name", "mobile", "city"));
        assertThat(sr.rows().get(0).values()).containsEntry("name", "Ganesh Traders").containsEntry("mobile", "9000054321");
        assertThat(sr.rows().get(0).notes()).noneMatch(n -> n.contains("taken out"));
        assertThat(sr.rows().get(1).values()).containsEntry("mobile", "9000011111");
    }

    // ------------------------------------------------------------------ dues

    @Test
    void dues_paidMarks_advances_badDates_andRepeats() {
        RawTable t = table("Customer|Bill No|Date|Amount|Paid",
                "Sharma Kirana|112|12/10/2026|6,000.00|",
                "Gupta Stores|118|31/02/2026|3,200|",
                "Verma Medical|140|25-Oct-2026|1,250.00|✓",
                "Patel Traders|141|26/10/2026|500 Cr|",
                "Joshi|142|26/10/2026|0|",
                "Sharma Kirana|112|12/10/2026|6,000.00|",
                "Mehta|150|27/10/2026|50,00,00,000|",
                "|151|27/10/2026|400|");
        InterpretedRows read = dues.rows(t, mapping(ImportTarget.DUES, t, "customer_name", "reference", "date", "amount", "paid"));
        assertThat(read.rows()).extracting(ImportRow::status).containsExactly(Status.OK, Status.CHECK, Status.CHECK,
                Status.SKIPPED_TOTAL, Status.SKIPPED_TOTAL, Status.CHECK, Status.UNREAD, Status.UNREAD);
        assertThat(read.rows().get(0).values()).containsEntry("date", LocalDate.of(2026, 10, 12)).containsEntry("reference", "112");
        assertThat(read.rows().get(1).values()).doesNotContainKey("date");
        assertThat(read.rows().get(2).values()).containsEntry("paid", true);
        assertThat(read.rows().get(3).notes()).anyMatch(n -> n.contains("advance"));
        assertThat(read.rows().get(5).notes()).anyMatch(n -> n.contains("same customer, bill and amount as row 2"));
        assertThat(read.rows().get(6).notes()).anyMatch(n -> n.contains("too large"));
    }

    // ------------------------------------------------------------------ fixes

    @Test
    void anUnreadRowFixedByTheOwner_isReadAgain_neverTrustedAsTyped() {
        RawTable t = table("Item|Qty|Rate|Disc|Amount", "Elbow 75MM|six|52.70|50%|1,317.50");
        InterpretedRows read = lines.rows(t, mapping(ImportTarget.PURCHASE_LINES, t, "name", "qty", "rate", "discount_percent", "amount"));
        ImportRow unread = read.rows().get(0);
        assertThat(unread.status()).isEqualTo(Status.UNREAD);

        ImportRow fixed = lines.fix(ImportTarget.PURCHASE_LINES, unread, Map.of("qty", "50"));
        assertThat(fixed.status()).isEqualTo(Status.OK);
        assertThat(dec(fixed.values().get("cost_price"))).isEqualByComparingTo("26.35");
        assertThat(fixed.raw()).isEqualTo(unread.raw());

        ImportRow stillBad = lines.fix(ImportTarget.PURCHASE_LINES, unread, Map.of("qty", "fifty", "hsn", "1234", "nope", "x"));
        assertThat(stillBad.status()).isEqualTo(Status.UNREAD);
        assertThat(stillBad.values()).doesNotContainKeys("hsn", "nope");

        ImportRow party = parties.fix(ImportTarget.CUSTOMERS, new ImportRow(3, 0, Status.UNREAD, Map.of(), List.of("", "98"), List.of(), null),
                Map.of("name", "Anil", "mobile", "+91 90000 12345", "balance", "1,200 Dr"));
        assertThat(party.status()).isEqualTo(Status.OK);
        assertThat(party.values()).containsEntry("mobile", "9000012345");
        assertThat(dec(party.values().get("balance"))).isEqualByComparingTo("1200.00");
    }

    @Test
    void indianAmountsAndValues() {
        assertThat(RowValues.amount("1,25,000.50").value()).isEqualByComparingTo("125000.50");
        assertThat(RowValues.amount("₹ 1,234/-").value()).isEqualByComparingTo("1234");
        assertThat(RowValues.amount("1,250-").value()).isEqualByComparingTo("1250");
        assertThat(RowValues.amount("(-)0.40").value()).isEqualByComparingTo("-0.40");
        assertThat(RowValues.amount("-$85 @ ₹ 83/$ = -₹ 705500.00").value()).isEqualByComparingTo("-705500.00");
        assertThat(RowValues.amount("105.00/PC").value()).isEqualByComparingTo("105");
        assertThat(RowValues.amount("1,2")).as("two numbers glued, or a European comma").isNull();
        assertThat(RowValues.amount("6 x 105")).isNull();
        assertThat(RowValues.amount("1.234,56")).isNull();
        assertThat(RowValues.amount("1234 Dr").debit()).isTrue();
        assertThat(RowValues.amount("1234 जमा").debit()).isFalse();
        assertThat(RowValues.quantity("60 PC")).isEqualTo(new RowValues.Qty(new BigDecimal("60"), "PC"));
        assertThat(RowValues.quantity("12.5kg").unit()).isEqualTo("KG");
        assertThat(RowValues.quantity("१२ बोरी").value()).isEqualByComparingTo("12");
        assertThat(RowValues.mobile("0731-2456789")).isNull();
        assertThat(RowValues.mobile("98260 11223, 94250 12345")).isEqualTo("9826011223");
        assertThat(RowValues.pin("452 001")).isEqualTo("452001");
        assertThat(RowValues.date("45000", LocalDate.of(2026, 11, 3))).isEqualTo(LocalDate.of(2023, 3, 15));
        assertThat(RowValues.date("1st Nov 2026", LocalDate.of(2026, 11, 3))).isEqualTo(LocalDate.of(2026, 11, 1));
        assertThat(RowValues.date("12/12/2026", LocalDate.of(2026, 11, 3))).as("in the future").isNull();
        assertThat(RowValues.clean("'=HYPERLINK(\"x\")")).as("Excel's text mark comes off; the text stays text").isEqualTo("=HYPERLINK(\"x\")");
    }

    // ------------------------------------------------------------------ cases and loose pieces on one line

    /**
     * Owner, 22 Nov 2026: a bill line with cases and loose pieces ("2 CS + 5 EA") is kept in pieces like
     * any case line, its loose pieces kept apart ({@link LineRows#LOOSE}) for the review to show the two as
     * the bill prints them; each piece costs the amount ÷ all the pieces.
     */
    @Test
    void casesAndLoosePieces_onOneLine_areReadInPieces_theLooseKeptApart() {
        RawTable t = table("Product Name|MRP|CS|Loose|Unit|Rate|Pieces in 1|Amount",
                // A piece's rate: (2 × 24 + 5) × 244.65.
                "CERELAC STG1 Wheat Apple 24x300g WS IN|280|2|5|CS|244.65||12,966.45",
                // A case's rate (24 × 52.42): 2 × 1,258.08 + 6 × 52.42.
                "MAGGI 2 MIN NDLs MSA 24x280G PR R2I|60|2|6|CS|1,258.08||2,830.68",
                // No count in the name: the bill's "Pieces in 1" (180), a case's rate.
                "XPERT BAR|10|2|20|CART|1,700.00|180|3,588.89",
                // The pieces in a box not known, no rate: checked, the cases and loose pieces still apart.
                "RADHEY OIL 1L|200|10|3|BOX|||5,000.00",
                // More loose pieces than a case holds: read, but checked.
                "KIT KAT 4F 24x41.5g|50|2|30|CS|42.50||3,315.00",
                // A line in pieces: its "loose" pieces are just pieces, nothing to split.
                "MUNCH 5/- 60X|5|50|5|PC|4.15||207.50");
        InterpretedRows read = lines.rows(t, mapping(ImportTarget.PURCHASE_LINES, t,
                "name", "mrp", "qty", "loose_pieces", "unit", "rate", "pieces_per_unit", "amount"));

        ImportRow cerelac = row(read, "CERELAC STG1 Wheat Apple 24x300g WS IN");
        assertThat(cerelac.status()).isEqualTo(Status.OK);
        assertThat(dec(cerelac.values().get("qty"))).as("2 × 24 + 5 pieces").isEqualByComparingTo("53");
        assertThat(dec(cerelac.values().get(LineRows.LOOSE))).isEqualByComparingTo("5");
        assertThat(cerelac.values().get(LineRows.CASE_UNIT)).isEqualTo("CS");
        assertThat(dec(cerelac.values().get(LineRows.CASE_SIZE))).isEqualByComparingTo("24");
        assertThat(dec(cerelac.values().get("cost_price"))).as("a piece's").isEqualByComparingTo("244.65");
        assertThat(cerelac.values().get("unit")).isEqualTo(com.server.util.Units.DEFAULT);
        assertThat(cerelac.notes()).contains("2 CS + 5 loose = 53 pieces (24 in 1 CS)");

        ImportRow maggi = row(read, "MAGGI 2 MIN NDLs MSA 24x280G PR R2I");
        assertThat(maggi.status()).isEqualTo(Status.OK);
        assertThat(dec(maggi.values().get("qty"))).isEqualByComparingTo("54");
        assertThat(dec(maggi.values().get(LineRows.LOOSE))).isEqualByComparingTo("6");
        assertThat(dec(maggi.values().get("cost_price"))).as("2,830.68 ÷ 54").isEqualByComparingTo("52.42");

        ImportRow xpert = row(read, "XPERT BAR");
        assertThat(xpert.status()).isEqualTo(Status.OK);
        assertThat(dec(xpert.values().get("qty"))).as("2 × 180 + 20").isEqualByComparingTo("380");
        assertThat(xpert.values().get(LineRows.CASE_UNIT)).isEqualTo("CART");
        assertThat(dec(xpert.values().get(LineRows.CASE_SIZE))).isEqualByComparingTo("180");
        assertThat(dec(xpert.values().get(LineRows.LOOSE))).isEqualByComparingTo("20");
        assertThat(dec(xpert.values().get("cost_price"))).as("3,588.89 ÷ 380").isEqualByComparingTo("9.44");

        ImportRow radhey = row(read, "RADHEY OIL 1L");
        assertThat(radhey.status()).isEqualTo(Status.CHECK);
        assertThat(dec(radhey.values().get("qty"))).as("the boxes, as read").isEqualByComparingTo("10");
        assertThat(dec(radhey.values().get(LineRows.LOOSE))).isEqualByComparingTo("3");
        assertThat(radhey.values()).doesNotContainKey(LineRows.CASE_SIZE);
        assertThat(radhey.notes()).anyMatch(n -> n.contains("10 BOX and 3 loose pieces: the bill doesn't say how many pieces are in 1 BOX"));

        ImportRow kitKat = row(read, "KIT KAT 4F 24x41.5g");
        assertThat(kitKat.status()).isEqualTo(Status.CHECK);
        assertThat(dec(kitKat.values().get("qty"))).as("2 × 24 + 30").isEqualByComparingTo("78");
        assertThat(kitKat.notes()).anyMatch(n -> n.contains("30 loose pieces is a whole CS or more"));

        ImportRow munch = row(read, "MUNCH 5/- 60X");
        assertThat(munch.status()).isEqualTo(Status.OK);
        assertThat(dec(munch.values().get("qty"))).isEqualByComparingTo("50");
        assertThat(munch.values()).doesNotContainKey(LineRows.LOOSE).doesNotContainKey(LineRows.CASE_SIZE);
    }

    @Test
    void noLoosePieces_leaveACaseLineAsBefore() {
        RawTable t = table("Product Name|MRP|CS|Loose|Unit|Rate|Amount",
                "CERELAC STG1 Wheat Apple 24x300g WS IN|280|2||CS|244.65|11,743.20",
                "CERELAC STG1 Wheat BIB 24x300g WS IN|250|1|0|CS|218.44|5,242.56");
        InterpretedRows read = lines.rows(t, mapping(ImportTarget.PURCHASE_LINES, t,
                "name", "mrp", "qty", "loose_pieces", "unit", "rate", "amount"));
        for (String name : List.of("CERELAC STG1 Wheat Apple 24x300g WS IN", "CERELAC STG1 Wheat BIB 24x300g WS IN")) {
            ImportRow r = row(read, name);
            assertThat(r.status()).as(name).isEqualTo(Status.OK);
            assertThat(r.values()).as(name).doesNotContainKey(LineRows.LOOSE);
            assertThat(dec(r.values().get(LineRows.CASE_SIZE))).as(name).isEqualByComparingTo("24");
        }
        assertThat(dec(row(read, "CERELAC STG1 Wheat Apple 24x300g WS IN").values().get("qty"))).isEqualByComparingTo("48");
    }

    @Test
    void aBoxLineWithNoCount_staysInBoxes_forTheReviewToAsk() {
        // Owner, 22 Nov 2026: Radhey's "10 BOX" never says the pieces in a box. The reader never guesses
        // one: the line stays 10 BOX at a box's cost, and the review asks "BOX of ?".
        RawTable t = table("Product Name|MRP|Qty|Unit|Rate|Amount",
                "RADHEY OIL 1L|165|10|BOX|1,800.00|18,000.00",
                "RADHEY OIL 5L|800|4|CTN||2,600.00");
        InterpretedRows read = lines.rows(t, mapping(ImportTarget.PURCHASE_LINES, t, "name", "mrp", "qty", "unit", "rate", "amount"));
        ImportRow oil = row(read, "RADHEY OIL 1L");
        assertThat(oil.status()).isEqualTo(Status.OK);
        assertThat(dec(oil.values().get("qty"))).isEqualByComparingTo("10");
        assertThat(oil.values().get("unit")).isEqualTo("BOX");
        assertThat(dec(oil.values().get("cost_price"))).as("a box's").isEqualByComparingTo("1800");
        assertThat(oil.values()).doesNotContainKey(LineRows.CASE_SIZE).doesNotContainKey(LineRows.CASE_UNIT);
        ImportRow five = row(read, "RADHEY OIL 5L");
        assertThat(dec(five.values().get("qty"))).isEqualByComparingTo("4");
        assertThat(five.values().get("unit")).isEqualTo("CTN");
        assertThat(dec(five.values().get("cost_price"))).isEqualByComparingTo("650");
        assertThat(five.values()).doesNotContainKey(LineRows.CASE_SIZE);
    }
}
