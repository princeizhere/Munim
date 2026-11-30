package com.server.astra;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.apache.pdfbox.text.PDFTextStripper;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MvcResult;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import tools.jackson.databind.JsonNode;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.SoftAssertions.assertSoftly;

/**
 * Live, 3 Nov 2026 ("Sandeep Traders"): a supplier's Tally invoice PDF imported on Products →
 * Bulk Import made 13 products named like "PLASTO PVC ELBOW 110MM 3,150.0050 %PC105.0060", with
 * no stock, no cost and price 0. Tally writes each item row's cells right to left after the name
 * (Amount, Disc. %, per, Rate, Quantity), so PDFBox's text in content-stream order glued them onto
 * the name, and the row parser, built for "name [category] [unit] qty rate", took it all as the name.
 * <p>
 * The invoice here is that one (DDS/2289/2026-27): the same 13 rows and columns, the same header,
 * ROUND OFF, CARTING and Total lines, each item row drawn as Tally does. The first check proves
 * PDFBox's default reading glues it exactly as it did live.
 * <p>
 * Read by the universal import (the old PDF row parser is gone since the cut-over): as the
 * Update Inventory review reads it (PURCHASE_LINES), and through the Products import button.
 * <p>
 * Correct: the text is read left to right by position, and each row as an invoice line: a clean
 * name, its quantity (opening stock) and unit, and its cost = amount ÷ quantity (the net rate paid,
 * discount off); no selling price, so the product is marked incomplete. ROUND OFF, CARTING and
 * Total are not products, and digits from other columns never go into a name.
 */
class TallyInvoicePdfImportTest extends R2TestBase {

    /** Sl, name, quantity, rate, discount %, amount: the invoice's 13 rows. */
    private static final String[][] ITEMS = {
            {"1", "PLASTO PVC ELBOW 110MM", "60", "105.00", "50", "3,150.00"},
            {"2", "PLASTO PVC TEE 110MM", "15", "150.40", "50", "1,128.00"},
            {"3", "PLASTO SWR NANHI TRAP 110X75MM", "25", "165.10", "50", "2,063.75"},
            {"4", "PLASTO PVC ELBOW 75MM", "50", "52.70", "50", "1,317.50"},
            {"5", "PLASTO SWR COUPLER 110MM", "20", "137.50", "50", "1,375.00"},
            {"6", "PLASTO SWR PLAIN TEE 110MM", "17", "227.10", "50", "1,930.35"},
            {"7", "PLASTO SWR PLAIN TEE 75MM", "46", "108.00", "50", "2,484.00"},
            {"8", "PLASTO PVC COUPLER 63MM", "24", "30.50", "50", "366.00"},
            {"9", "PLASTO SWR PIPE 110MM (ISI)", "30", "1,222.00", "60.40", "14,517.36"},
            {"10", "PLASTO SWR PIPE 75MM (ISI)", "30", "689.00", "60.40", "8,185.32"},
            {"11", "PLASTO PVC PIPE (4KG) (SMART 2340) 110MM", "10", "2,340.00", "60.40", "9,266.40"},
            {"12", "PLASTO PVC PIPE (4KG) 75MM", "10", "1,360.00", "60.40", "5,385.60"},
            {"13", "PLASTO PVC PIPE (6KG) 40MM (3MTR)", "20", "305.60", "60.40", "2,420.35"},
    };

    /** Each item's cost: its amount ÷ its quantity, to the paisa. */
    private static final Map<String, String> COST = Map.ofEntries(
            Map.entry("PLASTO PVC ELBOW 110MM", "52.50"),
            Map.entry("PLASTO PVC TEE 110MM", "75.20"),
            Map.entry("PLASTO SWR NANHI TRAP 110X75MM", "82.55"),
            Map.entry("PLASTO PVC ELBOW 75MM", "26.35"),
            Map.entry("PLASTO SWR COUPLER 110MM", "68.75"),
            Map.entry("PLASTO SWR PLAIN TEE 110MM", "113.55"),
            Map.entry("PLASTO SWR PLAIN TEE 75MM", "54.00"),
            Map.entry("PLASTO PVC COUPLER 63MM", "15.25"),
            Map.entry("PLASTO SWR PIPE 110MM (ISI)", "483.91"),
            Map.entry("PLASTO SWR PIPE 75MM (ISI)", "272.84"),
            Map.entry("PLASTO PVC PIPE (4KG) (SMART 2340) 110MM", "926.64"),
            Map.entry("PLASTO PVC PIPE (4KG) 75MM", "538.56"),
            Map.entry("PLASTO PVC PIPE (6KG) 40MM (3MTR)", "121.02"));

    private static final PDType1Font REGULAR = new PDType1Font(Standard14Fonts.FontName.HELVETICA);
    private static final PDType1Font BOLD = new PDType1Font(Standard14Fonts.FontName.HELVETICA_BOLD);
    private static final PDType1Font ITALIC = new PDType1Font(Standard14Fonts.FontName.HELVETICA_BOLD_OBLIQUE);

    /** Text drawn with its left edge at x. */
    private static void left(PDPageContentStream cs, PDType1Font font, float size, float x, float y, String text)
            throws IOException {
        cs.beginText();
        cs.setFont(font, size);
        cs.newLineAtOffset(x, y);
        cs.showText(text);
        cs.endText();
    }

    /** Text drawn with its right edge at x, as an invoice's number columns are. */
    private static void right(PDPageContentStream cs, PDType1Font font, float size, float x, float y, String text)
            throws IOException {
        left(cs, font, size, x - font.getStringWidth(text) / 1000 * size, y, text);
    }

    // The invoice's columns (A4, in points): Sl, Description, Quantity, Rate, per, Disc. %, Amount.
    private static final float SL = 40, NAME = 50, QTY_RIGHT = 372, RATE_RIGHT = 418, PER = 421,
            DISC_RIGHT = 470, AMOUNT_RIGHT = 540;

    /** The Tally invoice DDS/2289/2026-27, each item row's cells after the name drawn right to left. */
    static byte[] invoice() throws IOException {
        return invoice(false);
    }

    /** Each word of a name drawn on its own, a space's width after the last, as some PDF writers do. */
    private static void wordByWord(PDPageContentStream cs, PDType1Font font, float size, float x, float y, String text)
            throws IOException {
        float space = font.getStringWidth(" ") / 1000 * size;
        for (String word : text.split(" ")) {
            left(cs, font, size, x, y, word);
            x += font.getStringWidth(word) / 1000 * size + space;
        }
    }

    /** As {@link #invoice()}; with {@code wordByWord}, each word of a name drawn on its own. */
    static byte[] invoice(boolean wordByWord) throws IOException {
        try (PDDocument doc = new PDDocument(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            PDPage page = new PDPage(PDRectangle.A4);
            doc.addPage(page);
            try (PDPageContentStream cs = new PDPageContentStream(doc, page)) {
                left(cs, BOLD, 12, 260, 800, "INVOICE");
                left(cs, BOLD, 9, SL, 780, "DDS");
                left(cs, REGULAR, 8, 350, 780, "Invoice No.");
                left(cs, REGULAR, 8, 440, 780, "Dated");
                left(cs, REGULAR, 8, SL, 768, "Buyer (Bill to)");
                left(cs, BOLD, 8, 350, 768, "DDS/2289/2026-27");
                left(cs, BOLD, 8, 440, 768, "30-Sep-26");
                left(cs, BOLD, 9, SL, 754, "SANDEEP H/W SONSAR");
                left(cs, REGULAR, 8, 350, 754, "Delivery Note");
                left(cs, REGULAR, 9, SL, 740, "SONSAR");
                left(cs, REGULAR, 8, 350, 726, "Dispatch Doc No.");
                left(cs, REGULAR, 8, 440, 726, "Delivery Note Date");
                left(cs, REGULAR, 8, 350, 712, "Dispatched through");
                left(cs, REGULAR, 8, 440, 712, "Destination");

                float y = 690;
                left(cs, REGULAR, 5, SL - 3, y, "Sl");
                left(cs, REGULAR, 8, 150, y, "Description of Goods");
                left(cs, REGULAR, 8, 342, y, "Quantity");
                left(cs, REGULAR, 8, 390, y, "Rate");
                left(cs, REGULAR, 8, PER, y, "per");
                left(cs, REGULAR, 6, 440, y, "Disc. %");
                left(cs, REGULAR, 8, 505, y, "Amount");
                left(cs, REGULAR, 5, SL - 3, y - 7, "No.");

                y = 668;
                for (String[] item : ITEMS) {
                    // As Tally writes a row: the Sl and the name, then the cells right to left.
                    right(cs, REGULAR, item[0].length() > 1 ? 5 : 8, NAME - 2, y, item[0]);
                    if (wordByWord) wordByWord(cs, BOLD, 8.5f, NAME, y, item[1]); else left(cs, BOLD, 8.5f, NAME, y, item[1]);
                    right(cs, BOLD, 8.5f, AMOUNT_RIGHT, y, item[5]);
                    right(cs, REGULAR, item[4].contains(".") ? 5.5f : 8, DISC_RIGHT, y, item[4] + " %");
                    left(cs, REGULAR, 8, PER, y, "PC");
                    right(cs, REGULAR, 8, RATE_RIGHT, y, item[3]);
                    right(cs, BOLD, 8.5f, QTY_RIGHT, y, item[2] + " PC");
                    y -= 15.5f;
                }
                right(cs, REGULAR, 8.5f, AMOUNT_RIGHT, y, "53,589.63");
                y -= 18;
                right(cs, BOLD, 8.5f, AMOUNT_RIGHT, y, "0.37");
                right(cs, ITALIC, 8.5f, 330, y, "ROUND OFF");
                y -= 15.5f;
                right(cs, BOLD, 8.5f, AMOUNT_RIGHT, y, "950.00");
                right(cs, ITALIC, 8.5f, 330, y, "CARTING");

                y = 210;
                right(cs, REGULAR, 9, AMOUNT_RIGHT, y, "Rs. 54,540.00");
                right(cs, BOLD, 8.5f, QTY_RIGHT, y, "357 PC");
                right(cs, REGULAR, 8, 335, y, "Total");
                left(cs, REGULAR, 6, SL, y - 14, "Amount Chargeable (in words)");
                right(cs, REGULAR, 7, AMOUNT_RIGHT, y - 14, "E. & O.E");
                left(cs, BOLD, 8, SL, y - 28, "INR Fifty Four Thousand Five Hundred Forty Only");
                left(cs, REGULAR, 8, 390, y - 28, "Previous Balance  :");
                left(cs, REGULAR, 8, 390, y - 40, "Current Balance  :  Rs. 54,540.00 Dr");
                right(cs, BOLD, 6, AMOUNT_RIGHT, y - 52, "for DDS");
                left(cs, REGULAR, 6, SL, y - 60, "Remarks:");
                left(cs, REGULAR, 8, SL, y - 72, "NEW MAMA GARAJ (5 BORI / 1 BOX / 13 BNDL) LR");
                left(cs, REGULAR, 8, SL, y - 84, "NO 4169");
                right(cs, REGULAR, 6, AMOUNT_RIGHT, y - 90, "Authorised Signatory");
                left(cs, REGULAR, 8, 200, y - 110, "This is a Computer Generated Invoice");
            }
            doc.save(out);
            return out.toByteArray();
        }
    }

    /** One line as the universal import read it: its fields, and what happens to it. */
    private record Line(String status, String name, BigDecimal qty, String unit, BigDecimal cost, String raw) {}

    /**
     * The PDF's lines as the Update Inventory review reads them (POST /imports/read, PURCHASE_LINES):
     * every row but those left out (totals, charges, and a heading's stray piece: Tally's "No." under "Sl").
     */
    private List<Line> lines(byte[] pdf) throws Exception {
        MvcResult r = upload(owner, firmA, "/api/v1/imports/read?target=PURCHASE_LINES", "DDS-2289.pdf", "application/pdf", pdf);
        assertThat(status(r)).as(r.getResponse().getContentAsString()).isEqualTo(200);
        List<Line> lines = new ArrayList<>();
        for (JsonNode row : body(r).path("preview").path("rows")) {
            String st = row.path("status").asString();
            JsonNode v = row.path("values");
            if ("SKIPPED_TOTAL".equals(st)) continue;
            lines.add(new Line(st, v.path("name").isMissingNode() ? null : v.path("name").asString(),
                    v.path("qty").isMissingNode() ? null : v.path("qty").decimalValue(),
                    v.path("unit").isMissingNode() ? null : v.path("unit").asString(),
                    v.path("cost_price").isMissingNode() ? null : v.path("cost_price").decimalValue(),
                    row.path("raw").toString()));
        }
        return lines;
    }

    @Test
    void theFixtureReadsAsTheLiveImportDid_inContentStreamOrder() throws Exception {
        String text;
        try (PDDocument doc = Loader.loadPDF(invoice())) {
            text = new PDFTextStripper().getText(doc);
        }
        System.out.println("[TallyInvoice] PDFBox's default reading:\n" + text);
        // The names saved live, 3 Nov 2026.
        assertThat(text)
                .contains("PLASTO PVC ELBOW 110MM 3,150.0050 %PC105.0060 PC")
                .contains("PLASTO PVC TEE 110MM 1,128.0050 %PC150.4015 PC")
                .contains("PLASTO SWR NANHI TRAP 110X75MM 2,063.7550 %PC165.1025 PC")
                .contains("PLASTO SWR PIPE 110MM (ISI) 14,517.3660.40 %PC1,222.0030 PC")
                .contains("PLASTO PVC PIPE (6KG) 40MM (3MTR) 2,420.3560.40 %PC305.6020 PC");
    }

    @Test
    void eachRowOfATallyInvoice_isReadAsItsNameQuantityUnitAndCost() throws Exception {
        assertReadsAsTheInvoice(lines(invoice()));
    }

    /** The invoice's header, from the lines above its table: the seller, the invoice number and the date. */
    @Test
    void theInvoiceHeader_isReadFromItsTitles() throws Exception {
        MvcResult r = upload(owner, firmA, "/api/v1/imports/read?target=PURCHASE_LINES", "DDS-2289.pdf", "application/pdf", invoice());
        JsonNode p = body(r).path("preview");
        System.out.println("[TallyInvoice] titles " + p.path("titles") + " header " + p.path("header"));
        assertSoftly(s -> {
            s.assertThat(p.path("header").path("invoiceNumber").asString()).isEqualTo("DDS/2289/2026-27");
            s.assertThat(p.path("header").path("date").asString()).isEqualTo("2026-09-30");
            s.assertThat(p.path("header").path("party").asString()).isEqualTo("DDS");
        });
        // On the Products or Purchases import, it's an invoice, sent to the Update Inventory review.
        MvcResult asProducts = upload(owner, firmA, "/api/v1/imports/read?target=PRODUCTS", "DDS-2289.pdf", "application/pdf", invoice());
        JsonNode q = body(asProducts).path("preview");
        assertThat(q.path("docKind").asString()).isEqualTo("INVOICE");
        assertThat(q.path("suggestedTarget").asString()).isEqualTo("PURCHASE_LINES");
    }

    /**
     * Live, 3 Nov 2026: with "PLASTO PVC ELBOW 110MM" the firm's only product, six other fittings of
     * the invoice (PVC TEE 110MM, SWR COUPLER 110MM, …) were matched to it in the Update Inventory
     * review, and confirming put their stock into it. Only the same item and size is that product;
     * every other line is a new product. Both the review's reads are checked: the universal preview
     * and /bills/parse-image.
     */
    @Test
    void onlyTheSameItemAndSize_matchesAnExistingProduct() throws Exception {
        MvcResult made = call(owner, firmA, org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/api/v1/products"),
                Map.of("name", "PLASTO PVC ELBOW 110MM", "sellingPrice", 120, "stockQuantity", 0));
        assertThat(status(made)).as(made.getResponse().getContentAsString()).isEqualTo(201);
        long elbow = body(made).path("id").asLong();

        MvcResult r = upload(owner, firmA, "/api/v1/imports/read?target=PURCHASE_LINES", "DDS-2289.pdf", "application/pdf", invoice());
        List<String> matched = new ArrayList<>();
        for (JsonNode row : body(r).path("preview").path("rows")) {
            if (!row.path("match").isNull() && !row.path("match").isMissingNode()) {
                matched.add(row.path("values").path("name").asString() + " -> " + row.path("match").path("id").asLong());
            }
        }
        assertThat(matched).as("the preview's matches").containsExactly("PLASTO PVC ELBOW 110MM -> " + elbow);

        MvcResult parsed = upload(owner, firmA, "/api/v1/bills/parse-image", "DDS-2289.pdf", "application/pdf", invoice());
        assertThat(status(parsed)).as(parsed.getResponse().getContentAsString()).isEqualTo(200);
        List<String> review = new ArrayList<>();
        for (JsonNode item : body(parsed)) {
            if (!item.path("productId").isNull() && !item.path("productId").isMissingNode()) {
                review.add(item.path("parsedName").asString() + " -> " + item.path("productId").asLong());
            }
        }
        assertThat(review).as("the Update Inventory review's matches").containsExactly("PLASTO PVC ELBOW 110MM -> " + elbow);
    }

    @Test
    void aNameWrittenWordByWord_staysOneName() throws Exception {
        assertReadsAsTheInvoice(lines(invoice(true)));
    }

    private static void assertReadsAsTheInvoice(List<Line> rows) {
        rows.forEach(p -> System.out.println("[TallyInvoice] " + p));

        assertSoftly(s -> {
            s.assertThat(rows).as("one line per item row, nothing else").hasSize(ITEMS.length);
            for (int i = 0; i < Math.min(rows.size(), ITEMS.length); i++) {
                Line p = rows.get(i);
                String[] item = ITEMS[i];
                s.assertThat(p.name()).as("row %s name", item[0]).isEqualTo(item[1]);
                s.assertThat(p.qty()).as("row %s quantity", item[0]).isEqualByComparingTo(item[2]);
                s.assertThat(p.unit()).as("row %s unit", item[0]).isEqualTo("PC");
                s.assertThat(p.cost()).as("row %s cost (amount ÷ quantity)", item[0]).isEqualByComparingTo(COST.get(item[1]));
                s.assertThat(p.status()).as("row %s read", item[0]).isEqualTo("OK");
            }
            s.assertThat(rows).extracting(Line::name)
                    .as("no charge or total line is a line")
                    .noneMatch(n -> n != null && n.matches("(?i).*(round off|carting|total|amount|balance|sonsar|remarks).*"))
                    .as("no name holds another column's digits")
                    .noneMatch(n -> n != null && (n.matches(".*\\d[\\d,]*\\.\\d{2}.*") || n.contains("%")));
        });
    }

    @Test
    void importingTheInvoice_addsThe13ProductsWithStockAndCost_andTheTypedPrice() throws Exception {
        // The invoice gives no MRP and no sale price: both are typed for each line, as the review asks
        // (owner, 13 and 14 Nov 2026).
        MvcResult read = upload(owner, firmA, "/api/v1/imports/read?target=PRODUCTS", "DDS-2289.pdf", "application/pdf", invoice());
        assertThat(status(read)).as(read.getResponse().getContentAsString()).isEqualTo(200);
        JsonNode preview = body(read);
        List<Map<String, Object>> mrps = new ArrayList<>();
        for (JsonNode row : preview.path("preview").path("rows")) {
            if (!List.of("OK", "CHECK").contains(row.path("status").asString())) continue;
            mrps.add(Map.of("row", row.path("row").asInt(), "values", Map.of("mrp", "999", "sale_price", "999")));
        }
        MvcResult imp = call(owner, firmA, org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                .post("/api/v1/imports/" + preview.path("uploadId").asString() + "/start"), Map.of("fixedRows", mrps));
        System.out.println("[TallyInvoice] products import -> HTTP " + status(imp) + " " + imp.getResponse().getContentAsString());
        List<Map<String, Object>> stored = jdbc.queryForList(
                "SELECT p.name, p.unit, p.stock_quantity, p.cost_price, p.selling_price, p.is_incomplete,"
                        + " (SELECT SUM(ws.quantity) FROM warehouse_stock ws WHERE ws.product_id = p.id) AS godown_stock"
                        + " FROM products p WHERE p.shop_id = ? ORDER BY p.id", firmA.getId());
        stored.forEach(r -> System.out.println("[TallyInvoice] stored " + r));

        assertSoftly(s -> {
            s.assertThat(status(imp)).as("import status").isEqualTo(201);
            s.assertThat(stored).as("13 products").hasSize(ITEMS.length);
            for (int i = 0; i < Math.min(stored.size(), ITEMS.length); i++) {
                Map<String, Object> r = stored.get(i);
                String[] item = ITEMS[i];
                s.assertThat(r.get("name")).as("row %s name", item[0]).isEqualTo(item[1]);
                s.assertThat((BigDecimal) r.get("stock_quantity")).as("row %s opening stock", item[0])
                        .isEqualByComparingTo(item[2]);
                s.assertThat((BigDecimal) r.get("godown_stock")).as("row %s stock in the godown", item[0])
                        .isEqualByComparingTo(item[2]);
                s.assertThat(r.get("unit")).as("row %s unit", item[0]).isEqualTo("PC");
                s.assertThat((BigDecimal) r.get("cost_price")).as("row %s cost", item[0])
                        .isEqualByComparingTo(COST.get(item[1]));
                s.assertThat((BigDecimal) r.get("selling_price")).as("row %s price", item[0]).isEqualByComparingTo("999");
                s.assertThat(r.get("is_incomplete")).as("row %s has its price", item[0]).isEqualTo(false);
            }
        });
    }

    /** A row drawn left to right whose cells are far apart, one per string. */
    private static byte[] rowsInColumns(float[] xs, String[]... rows) throws IOException {
        try (PDDocument doc = new PDDocument(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            PDPage page = new PDPage(PDRectangle.A4);
            doc.addPage(page);
            try (PDPageContentStream cs = new PDPageContentStream(doc, page)) {
                left(cs, BOLD, 10, 40, 800, "Stock Summary");
                float y = 760;
                for (String[] row : rows) {
                    for (int i = 0; i < row.length; i++) left(cs, REGULAR, 9, xs[i], y, row[i]);
                    y -= 16;
                }
            }
            doc.save(out);
            return out.toByteArray();
        }
    }

    @Test
    void digitsFromAnotherColumn_neverGoIntoAName() throws Exception {
        float[] xs = {40, 70, 240, 330, 400, 460, 520};
        List<Line> rows = lines(rowsInColumns(xs,
                new String[]{"Sl", "Description of Goods", "HSN/SAC", "Quantity", "Rate", "per", "Amount"},
                // An HSN column between the name and the quantity: it is not part of the name.
                new String[]{"1", "BRASS BALL VALVE 15MM", "84818030", "12 PC", "250.00", "PC", "3,000.00"},
                // A row whose columns can't be read as an invoice line: never a name with "ABC 123" in it.
                new String[]{"2", "GATE VALVE 25MM", "ABC 123", "45.00"}));
        rows.forEach(p -> System.out.println("[TallyInvoice] columns: " + p));
        assertThat(rows).as("the lines read").isNotEmpty();

        assertSoftly(s -> {
            s.assertThat(rows).hasSize(2);
            s.assertThat(rows.get(0).name()).isEqualTo("BRASS BALL VALVE 15MM");
            s.assertThat(rows.get(0).qty()).isEqualByComparingTo("12");
            s.assertThat(rows.get(0).unit()).isEqualTo("PC");
            s.assertThat(rows.get(0).cost()).isEqualByComparingTo("250.00");
            s.assertThat(rows.get(0).status()).isEqualTo("OK");
            s.assertThat(rows.get(1).status()).as("the unreadable row is shown to fix, not imported").isIn("UNREAD", "CHECK");
            s.assertThat(rows).extracting(Line::name).noneMatch(n -> n != null && (n.contains("123") || n.contains("84818030")));
        });
    }
}
