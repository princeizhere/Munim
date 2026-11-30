package com.server.importing.read;

import com.server.importing.ImportFileException;
import com.server.importing.RawDocument;
import com.server.importing.RawTable;
import com.server.service.PdfImportText;
import com.server.util.FileBytes;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.Deflater;
import java.util.zip.DeflaterOutputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Stage 1 of the universal import (Task A): every fixture in {@code imports/universal/} read into
 * the {@link RawDocument} shape the later stages rely on: its kind and format, its tables, their
 * heading cells, titles and x-positions, its pages and notes. Then the edge cases: renamed files,
 * empty and damaged ones, passwords and bombs. Plain unit tests: no server, no database.
 */
class UniversalFileReaderTest {

    private static final long MB = 1024L * 1024;
    private final UniversalFileReader reader = new UniversalFileReader();

    private RawDocument read(String fixture) {
        RawDocument doc = reader.read(UniversalFixtures.read(fixture), fixture, null);
        print(doc);
        return doc;
    }

    private static void print(RawDocument doc) {
        System.out.printf("[UniversalRead] %s: %s %s pages=%d tables=%d images=%d notes=%s%n", doc.fileName(), doc.format(),
                doc.kind(), doc.pages(), doc.tables().size(), doc.images().size(), doc.notes());
        for (RawTable t : doc.tables()) {
            System.out.printf("[UniversalRead]   table '%s' page=%d rows=%d merged=%d titles=%s%n", t.name(), t.page(),
                    t.cells().size(), t.merged().size(), t.titles());
            for (int r = 0; r < Math.min(t.cells().size(), 30); r++) {
                System.out.printf("[UniversalRead]     %2d %s%s%n", r, t.cells().get(r), t.x() == null ? "" : " x=" + t.x().get(r));
            }
        }
    }

    /** Every table's x-positions, when known, are in the shape of its cells. */
    private static void assertShape(RawDocument doc) {
        assertThat(doc.sha256()).hasSize(64);
        for (RawTable t : doc.tables()) {
            assertThat(t.cells()).as("no empty trailing row").isNotEmpty();
            assertThat(t.cells().get(t.cells().size() - 1)).as("the last row has something").isNotEmpty();
            for (List<String> row : t.cells()) {
                assertThat(row).doesNotContainNull();
                for (String c : row) assertThat(c).isEqualTo(c.strip());
            }
            if (t.x() != null) {
                assertThat(t.x()).hasSameSizeAs(t.cells());
                for (int r = 0; r < t.cells().size(); r++) assertThat(t.x().get(r)).hasSameSizeAs(t.cells().get(r));
            }
        }
        if (doc.kind() == RawDocument.Kind.TEXT) assertThat(doc.images()).isEmpty();
        else assertThat(doc.tables()).isEmpty();
    }

    // ------------------------------------------------------------------ Excel

    @Test
    void aBusyStockStatus_hasItsTitlesAndTwoRowHeadingsFilledIn_andItsSpacerColumnLeftOut() {
        RawDocument doc = read("busy-stock-status.xlsx");
        assertShape(doc);
        assertThat(doc.format()).isEqualTo(RawDocument.Format.XLSX);
        assertThat(doc.kind()).isEqualTo(RawDocument.Kind.TEXT);
        assertThat(doc.pages()).isEqualTo(1);
        assertThat(doc.tables()).hasSize(1);
        RawTable t = doc.tables().get(0);
        assertThat(t.name()).isEqualTo("Stock Status");
        assertThat(t.page()).isZero();
        assertThat(t.x()).isNull();
        // Titles: merged across every column, the value in each.
        assertThat(t.cells().get(0)).containsOnly("SHREE GANESH TRADERS (2026-27)").hasSize(6);
        assertThat(t.cells().get(2)).first().isEqualTo("As on 31-03-2026");
        assertThat(t.cells().get(3)).as("the blank row keeps its place").isEmpty();
        // Two-row headings: "Opening" over "Qty | Value", Item Name and Rate merged down; column B (empty) gone.
        assertThat(t.cells().get(4)).containsExactly("Item Name", "Opening", "Opening", "Closing", "Closing", "Rate");
        assertThat(t.cells().get(5)).containsExactly("Item Name", "Qty", "Value", "Qty", "Value", "Rate");
        assertThat(t.merged()).contains(new RawTable.CellRange(0, 0, 0, 5), new RawTable.CellRange(4, 5, 0, 0),
                new RawTable.CellRange(4, 4, 1, 2), new RawTable.CellRange(4, 4, 3, 4), new RawTable.CellRange(4, 5, 5, 5));
        assertThat(t.cells().get(6)).containsExactly("PIPES");
        assertThat(t.cells().get(7)).containsExactly("PLASTO PVC PIPE 110MM", "40", "36800", "25", "23000", "920");
        assertThat(t.cells().get(12)).first().isEqualTo("Total");
        assertThat(t.cells().get(12)).as("the formula's saved value").contains("110570");
        assertThat(doc.text()).contains("SHREE GANESH TRADERS").contains("PLASTO PVC ELBOW 110MM");
    }

    @Test
    void aWorkbookWithItsDataOnSheet2_isReadSheetBySheet_theEmptyOneLeftOut() {
        RawDocument doc = read("multi-sheet-parties.xlsx");
        assertShape(doc);
        assertThat(doc.pages()).as("sheets in the workbook").isEqualTo(3);
        assertThat(doc.tables()).extracting(RawTable::name).containsExactly("Parties", "Notes");
        RawTable parties = doc.tables().get(0);
        assertThat(parties.cells().get(0)).containsExactly("Party Name", "Mobile", "City", "Closing Balance");
        assertThat(parties.cells()).hasSize(4);
        assertThat(parties.cells().get(1)).containsExactly("Sharma Kirana Store", "9876543210", "Indore", "4,500.00 Dr");
    }

    @Test
    void anOldXls_isRead_mergedTitleFilled_dateAsIso_formulaAsItsValue() {
        RawDocument doc = read("old-format-items.xls");
        assertShape(doc);
        assertThat(doc.format()).isEqualTo(RawDocument.Format.XLS);
        RawTable t = doc.tables().get(0);
        assertThat(t.cells().get(0)).containsExactly("Price List", "Price List", "Price List", "Price List");
        assertThat(t.cells().get(1)).containsExactly("Item", "Unit", "Rate", "Updated");
        assertThat(t.cells().get(2)).containsExactly("Tata Salt 1kg", "PC", "28", "2026-03-31");
        assertThat(t.cells().get(5)).containsExactly("Total", "", "203");
        assertThat(t.merged()).containsExactly(new RawTable.CellRange(0, 0, 0, 3));
    }

    @Test
    void numbersStoredAsText_dateSerials_formulas_andApostrophes() {
        RawDocument doc = read("numbers-as-text-and-dates.xlsx");
        assertShape(doc);
        RawTable t = doc.tables().get(0);
        assertThat(t.cells().get(1)).containsExactly(
                "00123",                // a number stored as text keeps its zeros
                "Parle-G",              // trimmed, no-break space too
                "9876543210",           // a mobile as a number: every digit
                "8901234567890",        // a barcode: never 8.90123E+12
                "2026-09-30",           // a date: yyyy-MM-dd, never Excel's m/d/yy
                "46295",                // a bare serial in a General cell: left as the number
                "18%",                  // a percentage as shown
                "1,250.00",             // text as written
                "10.5",
                "13125",                // the formula's saved value
                "=HYPERLINK(\"http://example.invalid\",\"click\")"); // a formula-like text stays text
        assertThat(t.cells().get(2)).as("Excel's keep-as-text apostrophe left out").containsExactly("00456", "=SUM(A1:A2)");
    }

    @Test
    void aWorkbookWithNoRows_isATextDocumentWithNoTables() {
        RawDocument doc = read("no-rows.xlsx");
        assertThat(doc.kind()).isEqualTo(RawDocument.Kind.TEXT);
        assertThat(doc.tables()).isEmpty();
        assertThat(doc.notes()).contains("The workbook has no rows.");
    }

    @Test
    void aPasswordProtectedWorkbook_isRefusedClearly() {
        assertThatThrownBy(() -> read("password-protected.xlsx"))
                .isInstanceOf(ImportFileException.class).hasMessageContaining("password-protected");
    }

    @Test
    void aCsvThatIsReallyAnXlsx_isReadAsTheWorkbook() {
        RawDocument doc = read("parties-really-xlsx.csv");
        assertThat(doc.format()).isEqualTo(RawDocument.Format.XLSX);
        assertThat(doc.tables().get(0).cells().get(0)).containsExactly("Party Name", "Mobile", "City", "Closing Balance");
    }

    // ------------------------------------------------------------------ text files

    @Test
    void aUtf16Tsv_isReadWithItsHindi() {
        RawDocument doc = read("utf16-parties.tsv");
        assertShape(doc);
        assertThat(doc.format()).isEqualTo(RawDocument.Format.CSV);
        RawTable t = doc.tables().get(0);
        assertThat(t.name()).isEqualTo("utf16-parties.tsv");
        assertThat(t.cells()).containsExactly(
                List.of("Name", "Mobile", "City", "Balance"),
                List.of("राम किराना स्टोर", "9876543210", "इंदौर", "4500"),
                List.of("Gupta Hardware", "9812345678", "Dewas", "12250.50"));
    }

    @Test
    void aWindows1252CsvWithSemicolons_isReadInItsEncoding() {
        RawDocument doc = read("windows-1252-semicolon.csv");
        assertShape(doc);
        assertThat(doc.tables().get(0).cells()).containsExactly(
                List.of("Name", "City", "Balance"),
                List.of("Café Rao", "Pune", "1.250,00"),
                List.of("Müller Exports", "Surat", "€ 300,00"));
    }

    @Test
    void aUtf8CsvWithAMarkAndHindiHeadings_keepsTheHeadings() {
        RawDocument doc = read("hindi-headings-bom.csv");
        assertShape(doc);
        RawTable t = doc.tables().get(0);
        assertThat(t.cells().get(0)).containsExactly("नाम", "मोबाइल", "शहर", "बकाया");
        assertThat(t.cells().get(1)).containsExactly("शर्मा जनरल स्टोर", "9876543210", "भोपाल", "1,500");
    }

    @Test
    void quotedCellsWithLineBreaks_separatorsAndQuotes_areOneCellEach() {
        RawDocument doc = read("quoted-multiline.csv");
        assertShape(doc);
        RawTable t = doc.tables().get(0);
        assertThat(t.cells().get(0)).containsExactly("Name", "Address", "Mobile", "Note");
        assertThat(t.cells().get(1)).containsExactly("Sharma Traders", "Shop 12, Main Road", "9876543210", "Says \"call first\"");
        assertThat(t.cells().get(2)).containsExactly("Gupta Stores", "Plot 4 Near Bus Stand", "9812345678",
                "=HYPERLINK(\"http://example.invalid\",\"x\")");
        assertThat(t.cells().get(3)).as("the blank line keeps its place").isEmpty();
        assertThat(t.cells().get(4)).containsExactly("Verma & Sons", "Sadar Bazar", "9898989898");
    }

    @Test
    void aPipeSeparatedTxt_andAFixedWidthReport_areSplitIntoColumns() {
        RawDocument pipes = read("pipe-separated.txt");
        assertThat(pipes.tables().get(0).cells().get(0)).containsExactly("Item", "Qty", "Rate");
        assertThat(pipes.tables().get(0).cells().get(3)).containsExactly("Surf Excel 1kg", "12", "135.00");
        RawDocument fixed = read("fixed-width-report.txt");
        assertShape(fixed);
        List<List<String>> cells = fixed.tables().get(0).cells();
        assertThat(cells.get(0)).containsExactly("STOCK SUMMARY");
        assertThat(cells.get(1)).containsExactly("Item Name", "Qty", "Rate", "Value");
        assertThat(cells.get(4)).containsExactly("Fortune Oil 1L", "12", "165.00", "1980.00");
    }

    @Test
    void anExcelExportThatIsAWebPage_isReadAsItsTable() {
        RawDocument doc = read("web-page-export.xls");
        assertShape(doc);
        assertThat(doc.format()).isEqualTo(RawDocument.Format.XLS);
        assertThat(doc.tables()).hasSize(1);
        List<List<String>> cells = doc.tables().get(0).cells();
        assertThat(cells.get(0)).containsOnly("Party Ledger").hasSize(3);
        assertThat(cells.get(1)).containsExactly("Party", "City", "Balance");
        assertThat(cells.get(2)).containsExactly("Sharma & Sons", "Indore", "1,200.00 Dr");
        assertThat(cells.get(3)).as("the rowspan filled down").containsExactly("Gupta's Store", "Indore", "₹ 300.00 Cr");
        assertThat(doc.text()).doesNotContain("no").doesNotContain("color");
    }

    @Test
    void separators_areTheOnesMostLinesAgreeOn() {
        assertThat(TextTables.separator("a,b,c\n1,2,3\n")).isEqualTo(',');
        assertThat(TextTables.separator("Name;Amount\nA;1,50\nB;2,75\n")).as("commas inside amounts").isEqualTo(';');
        assertThat(TextTables.separator("a\tb\n1\t2\n")).isEqualTo('\t');
        assertThat(TextTables.separator("a|b|c\nx|y|z\n")).isEqualTo('|');
        assertThat(TextTables.separator("\"Shah, Ravi\";Pune\n\"Rao, K\";Goa\n")).as("quoted commas don't count").isEqualTo(';');
        assertThat(TextTables.separator("just one column\nanother\n")).isEqualTo((char) 0);
    }

    @Test
    void encodings_utf8WithAFewBrokenBytes_staysUtf8() {
        byte[] hindi = "नाम,शहर\nराम,इंदौर\nश्याम,भोपाल\n".getBytes(StandardCharsets.UTF_8);
        byte[] broken = Arrays.copyOf(hindi, hindi.length + 2);
        broken[hindi.length] = (byte) 0xE0; // a character cut short at the end
        broken[hindi.length + 1] = '\n';
        assertThat(TextTables.decode(broken)).startsWith("नाम,शहर").contains("भोपाल");
        assertThat(TextTables.decode("Café".getBytes(java.nio.charset.Charset.forName("windows-1252")))).isEqualTo("Café");
        byte[] utf16be = "Name\tCity\n".getBytes(StandardCharsets.UTF_16BE);
        assertThat(TextTables.decode(utf16be)).as("UTF-16 without its mark").isEqualTo("Name\tCity\n");
    }

    @Test
    void anEmptyFile_isRefused() {
        assertThatThrownBy(() -> read("empty.csv")).isInstanceOf(ImportFileException.class).hasMessage("This file is empty.");
        assertThatThrownBy(() -> reader.read(null, "x.csv", null)).isInstanceOf(ImportFileException.class);
        RawDocument blank = reader.read("\n\n   \n".getBytes(StandardCharsets.UTF_8), "blank.csv", "text/csv");
        assertThat(blank.kind()).isEqualTo(RawDocument.Kind.TEXT);
        assertThat(blank.tables()).isEmpty();
        assertThat(blank.notes()).contains("The file has no rows.");
    }

    // ------------------------------------------------------------------ PDFs

    @Test
    void theTallyInvoicePdf_isAPageTable_titlesAbove_cellsWithPositions() {
        RawDocument doc = read("tally-invoice-dds-2289.pdf");
        assertShape(doc);
        assertThat(doc.format()).isEqualTo(RawDocument.Format.PDF);
        assertThat(doc.kind()).isEqualTo(RawDocument.Kind.TEXT);
        assertThat(doc.pages()).isEqualTo(1);
        assertThat(doc.tables()).hasSize(1);
        RawTable t = doc.tables().get(0);
        assertThat(t.name()).isEqualTo("Page 1");
        assertThat(t.page()).isEqualTo(1);
        assertThat(String.join("\n", t.titles())).contains("INVOICE").contains("DDS/2289/2026-27").contains("SANDEEP H/W SONSAR");
        assertThat(t.cells().get(0)).as("the heading row first").contains("Description of Goods", "Quantity", "Amount")
                .anyMatch(c -> c.startsWith("Rate"));
        // Each item row: the name in a cell of its own (after the serial), no other column glued on.
        for (String[] item : UniversalFixtures.DDS_ITEMS) {
            List<String> row = t.cells().stream().filter(r -> r.stream().anyMatch(c -> c.endsWith(item[1]))).findFirst().orElseThrow();
            assertThat(row).as("row %s", item[0]).contains(item[2] + " PC", item[5]);
            assertThat(row.stream().filter(c -> c.contains("PLASTO"))).allMatch(c -> !c.matches(".*\\d[\\d,]*\\.\\d{2}.*"));
        }
        // The x-positions line columns up: every row's amount cell ends at the same right edge, left of the page's middle for names.
        int nameRow = 2;
        assertThat(t.x().get(nameRow).get(0)).isLessThan(60f);
        assertThat(doc.text()).contains("ROUND OFF").contains("Current Balance");
    }

    @Test
    void aTallyPrimePrint_joinsWrappedNamesBack_andKeepsTheSellerAndBuyerAsTitles() {
        RawDocument doc = read("tallyprime-tax-invoice.pdf");
        assertShape(doc);
        RawTable t = doc.tables().get(0);
        assertThat(String.join("\n", t.titles())).contains("Tax Invoice").contains("MAHAVIR SANITARY STORES")
                .contains("GUPTA HARDWARE").contains("MSS/102/26-27");
        assertThat(t.cells().get(0)).containsExactly("Sl No.", "Description of Goods", "HSN/SAC", "Quantity", "Rate", "per", "Amount");
        for (String[] item : UniversalFixtures.PRIME_ITEMS) {
            String name = item[2].isEmpty() ? item[1] : item[1] + " " + item[2];
            assertThat(t.cells()).as("item %s", item[0]).anySatisfy(row -> assertThat(row).containsExactly(
                    item[0], name, item[3], item[4], item[5], "NOS", item[6]));
            if (!item[2].isEmpty()) {
                assertThat(t.cells()).as("the wrapped line isn't a row of its own").noneMatch(row -> row.equals(List.of(item[2])));
            }
        }
        int first = 1;
        assertThat(t.x().get(first).get(1)).as("the name column's x").isBetween(61f, 63f);
        assertThat(t.cells()).anySatisfy(row -> assertThat(row).contains("Output CGST @ 9%", "2,423.25"));
    }

    @Test
    void aScannedPdf_isDrawnForVision_eachPageAJpegWithinTheLimits() throws Exception {
        RawDocument doc = read("scanned-invoice.pdf");
        assertShape(doc);
        assertThat(doc.format()).isEqualTo(RawDocument.Format.PDF);
        assertThat(doc.kind()).isEqualTo(RawDocument.Kind.SCANNED);
        assertThat(doc.pages()).isEqualTo(2);
        assertThat(doc.images()).hasSize(2);
        assertThat(doc.notes()).contains("This PDF is a scan: its pages are read from their pictures.");
        for (RawDocument.PageImage image : doc.images()) {
            assertThat(image.contentType()).isEqualTo("image/jpeg");
            assertThat(FileBytes.photo(image.bytes())).isEqualTo(FileBytes.Photo.JPEG);
            BufferedImage decoded = ImageIO.read(new ByteArrayInputStream(image.bytes()));
            assertThat(decoded.getWidth()).isEqualTo(image.width());
            assertThat(decoded.getHeight()).isEqualTo(image.height());
            assertThat(Math.max(image.width(), image.height())).isLessThanOrEqualTo(2400);
            // A4 at 150 DPI is 1240 × 1754: 150 DPI is the cap here, not 2400 px.
            assertThat(image.width()).isBetween(1235, 1245);
            // The page isn't blank: the bill's dark text is on it.
            assertThat(darkShare(decoded)).as("page %d has ink", image.page()).isGreaterThan(0.002);
        }
        assertThat(doc.images()).extracting(RawDocument.PageImage::page).containsExactly(1, 2);
    }

    @Test
    void moreThan5ScannedPages_only5AreDrawn_andTheNoteSaysSo() throws Exception {
        byte[] pdf;
        try (PDDocument doc = new PDDocument(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            var image = org.apache.pdfbox.pdmodel.graphics.image.JPEGFactory.createFromImage(doc,
                    UniversalFixtures.billImage(BufferedImage.TYPE_INT_RGB), 0.6f);
            for (int i = 0; i < 7; i++) {
                PDPage page = new PDPage(new PDRectangle(2000, 3000)); // a large page: 2400 px is the cap
                doc.addPage(page);
                try (PDPageContentStream cs = new PDPageContentStream(doc, page)) {
                    cs.drawImage(image, 0, 0, 2000, 3000);
                }
            }
            doc.save(out);
            pdf = out.toByteArray();
        }
        RawDocument doc = reader.read(pdf, "seven.pdf", "application/pdf");
        print(doc);
        assertThat(doc.kind()).isEqualTo(RawDocument.Kind.SCANNED);
        assertThat(doc.pages()).isEqualTo(7);
        assertThat(doc.images()).hasSize(RawDocument.MAX_VISION_PAGES);
        assertThat(doc.notes()).contains("Only the first 5 of 7 pages are read.");
        for (RawDocument.PageImage image : doc.images()) assertThat(image.height()).isEqualTo(2400);
    }

    /** A text PDF of {@code pages} pages, each a heading and two rows; the pages in {@code scanned} a picture only. */
    private static byte[] listPdf(int pages, int... scanned) throws IOException {
        try (PDDocument doc = new PDDocument(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            var font = new org.apache.pdfbox.pdmodel.font.PDType1Font(org.apache.pdfbox.pdmodel.font.Standard14Fonts.FontName.HELVETICA);
            var picture = org.apache.pdfbox.pdmodel.graphics.image.JPEGFactory.createFromImage(doc,
                    UniversalFixtures.billImage(BufferedImage.TYPE_INT_RGB), 0.5f);
            for (int p = 1; p <= pages; p++) {
                PDPage page = new PDPage(PDRectangle.A4);
                doc.addPage(page);
                try (PDPageContentStream cs = new PDPageContentStream(doc, page)) {
                    final int n = p;
                    if (Arrays.stream(scanned).anyMatch(x -> x == n)) {
                        cs.drawImage(picture, 0, 0, 595, 842);
                        continue;
                    }
                    String[][] rows = {{"Party Name", "City", "Balance"}, {"Party " + p + "A", "Indore", "1,200.00 Dr"},
                            {"Party " + p + "B", "Dewas", "300.00 Cr"}};
                    float y = 780;
                    for (String[] row : rows) {
                        float[] xs = {40, 250, 420};
                        for (int i = 0; i < row.length; i++) {
                            cs.beginText();
                            cs.setFont(font, 10);
                            cs.newLineAtOffset(xs[i], y);
                            cs.showText(row[i]);
                            cs.endText();
                        }
                        y -= 18;
                    }
                }
            }
            doc.save(out);
            return out.toByteArray();
        }
    }

    @Test
    void aMultiPageTextPdf_isATablePerPage_eachWithItsPage() throws Exception {
        RawDocument doc = reader.read(listPdf(3), "parties.pdf", "application/pdf");
        print(doc);
        assertShape(doc);
        assertThat(doc.kind()).isEqualTo(RawDocument.Kind.TEXT);
        assertThat(doc.pages()).isEqualTo(3);
        assertThat(doc.tables()).extracting(RawTable::page).containsExactly(1, 2, 3);
        assertThat(doc.tables()).extracting(RawTable::name).containsExactly("Page 1", "Page 2", "Page 3");
        assertThat(doc.tables().get(1).cells()).containsExactly(List.of("Party Name", "City", "Balance"),
                List.of("Party 2A", "Indore", "1,200.00 Dr"), List.of("Party 2B", "Dewas", "300.00 Cr"));
        assertThat(doc.tables().get(1).x().get(1)).containsExactly(40f, 250f, 420f);
    }

    @Test
    void aTextPdfWithAScannedPage_staysText_andSaysWhichPageIsLeftOut() throws Exception {
        RawDocument doc = reader.read(listPdf(4, 3), "mixed.pdf", null);
        print(doc);
        assertThat(doc.kind()).isEqualTo(RawDocument.Kind.TEXT);
        assertThat(doc.tables()).extracting(RawTable::page).containsExactly(1, 2, 4);
        assertThat(doc.notes()).containsExactly("Page 3 is a picture with no text; it is left out.");
        RawDocument scan = reader.read(listPdf(5, 1, 2, 3, 4), "mostly-scanned.pdf", null);
        assertThat(scan.kind()).as("4 of 5 pages are pictures: 80%").isEqualTo(RawDocument.Kind.SCANNED);
        assertThat(scan.images()).hasSize(5);
    }

    @Test
    void aPasswordProtectedPdf_isRefusedClearly() throws Exception {
        byte[] pdf;
        try (PDDocument doc = org.apache.pdfbox.Loader.loadPDF(listPdf(1)); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            var policy = new org.apache.pdfbox.pdmodel.encryption.StandardProtectionPolicy("owner-secret", "open-secret",
                    new org.apache.pdfbox.pdmodel.encryption.AccessPermission());
            policy.setEncryptionKeyLength(128);
            doc.protect(policy);
            doc.save(out);
            pdf = out.toByteArray();
        }
        assertThatThrownBy(() -> reader.read(pdf, "locked.pdf", null))
                .isInstanceOf(ImportFileException.class).hasMessage(PdfImportText.PASSWORD);
    }

    @Test
    void blankCellsInATextPdf_stayBlank_eachCellUnderItsHeading() {
        RawDocument dues = read("dues-blank-mobile.pdf");
        assertShape(dues);
        RawTable t = dues.tables().get(0);
        assertThat(t.titles()).containsExactly("Dues List (Baki)");
        assertThat(t.cells()).containsExactly(
                List.of("S.No", "Customer Name", "Mobile", "Bill No.", "Amount"),
                List.of("1", "Ganesh Kirana Traders", "9876500000", "B-101", "1,500.00"),
                List.of("2", "Sharma General Store", "", "B-102", "2,250.50"),
                List.of("3", "Verma & Sons", "9812300000", "", "600.00"),
                // One string, its words a space apart: the serial and the mobile split off by what they are.
                List.of("4", "Gupta Hardware Traders", "9898900000"),
                List.of("5", "Jain Provision", "", "", "75.00"));
        assertThat(t.x().get(2)).as("a blank cell takes its heading's x").containsExactly(40f, 80f, 250f, 340f,
                t.x().get(2).get(4));
        assertThat(t.x().get(2).get(4)).isBetween(480f, 520f);

        RawTable customers = read("customers-blank-city.pdf").tables().get(0);
        assertThat(customers.cells()).containsExactly(
                List.of("Sl", "Party Name", "Mobile", "City", "Balance"),
                List.of("1", "Agarwal Stores", "9826011111", "Indore", "4,500.00 Dr"),
                List.of("2", "Bansal Traders", "9826022222", "", "1,200.00 Cr"),
                List.of("3", "Chouhan Kirana", "", "Dewas", "300.00 Dr"),
                List.of("4", "Dubey Medical", "", "", "0.00"));
    }

    @Test
    void aLineOfOneCell_isSplitByWhereItsWordsSit_orLeftAsRead() throws Exception {
        // Words close together (no column gap) but each under its heading: split where they sit.
        RawTable near = reader.read(UniversalFixtures.listPdf("Parties", new float[]{40, 60, 215, 300}, new boolean[4],
                new String[]{"Sl", "Name", "Phone", "Town"},
                new String[]{"1", "Ram Traders", "9876500001", "Indore"},
                new String[]{"2 Shyam Stores", null, "9876500002", "Ujjain"}), "near.pdf", null).tables().get(0);
        assertThat(near.cells().get(2)).containsExactly("2", "Shyam Stores", "9876500002", "Ujjain");
        // No heading names the trailing number: the line is left for Stage 4 as read.
        RawTable unnamed = reader.read(UniversalFixtures.listPdf("Items", new float[]{40, 80, 300}, new boolean[3],
                new String[]{"S.No", "Item", "Code"},
                new String[]{"1", "Tata Salt", "TS-1"},
                new String[]{"2", "Parle-G", "PG-2"},
                new String[]{"3 Fortune Oil 1,250.00"}), "items.pdf", null).tables().get(0);
        assertThat(unnamed.cells().get(3)).containsExactly("3", "Fortune Oil 1,250.00");
    }

    @Test
    void aKrutiDevPdf_isJunkText_soItsPagesAreDrawn() {
        RawDocument doc = read("kruti-dev-price-list.pdf");
        assertShape(doc);
        assertThat(doc.kind()).isEqualTo(RawDocument.Kind.SCANNED);
        assertThat(doc.images()).hasSize(1);
        assertThat(doc.notes()).anyMatch(n -> n.contains("old Hindi font"));
        assertThat(doc.text()).as("its junk text isn't passed on").isEmpty();
    }

    @Test
    void junkText_isToldFromRealText() {
        String kruti = String.join("\n", UniversalFixtures.KRUTI_LINES) + "\njke ,d vPNk yM+dk gSA mldk uke eksgu gSA"
                + " og fnYyh esa jgrk gSA mldh nqdku cgqr cM+h gSA";
        assertThat(PdfKind.junk(kruti)).isEqualTo(PdfKind.Verdict.LEGACY_FONT);
        assertThat(PdfKind.junk("   "
                + ""))
                .as("glyphs with no Unicode").isEqualTo(PdfKind.Verdict.GARBLED);
        String english = "1 PLASTO PVC ELBOW 110MM 60 PC 105.00 3,150.00\nSharma Kirana Store Indore 9876543210 4,500.00 Dr\n"
                + "Description of Goods Quantity Rate per Amount Total Round Off Carting Krishna Kumar Kirana\n"
                + "McDonald's iPhone charger PhonePe Ashok Kumar Lakshmi Traders Kanak Kirana Kishan Khandelwal";
        assertThat(PdfKind.junk(english)).isEqualTo(PdfKind.Verdict.TEXT);
        assertThat(PdfKind.junk("राम किराना स्टोर इंदौर 4500 बकाया शर्मा जनरल स्टोर भोपाल 1500 नाम मोबाइल शहर"))
                .isEqualTo(PdfKind.Verdict.TEXT);
    }

    @Test
    void aPdfThatIsReallyAJpeg_isReadAsThePhoto() {
        RawDocument doc = read("bill-photo-really-jpg.pdf");
        assertShape(doc);
        assertThat(doc.format()).isEqualTo(RawDocument.Format.JPEG);
        assertThat(doc.kind()).isEqualTo(RawDocument.Kind.IMAGE);
        assertThat(doc.images()).singleElement().satisfies(i -> {
            assertThat(i.page()).isEqualTo(1);
            assertThat(i.contentType()).isEqualTo("image/jpeg");
            assertThat(i.width()).isEqualTo(1240);
            assertThat(i.height()).isEqualTo(1754);
        });
    }

    @Test
    void photos_pngAndWebp_passWithTheirSizeFromTheHeader() throws Exception {
        ByteArrayOutputStream png = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(320, 200, BufferedImage.TYPE_INT_RGB), "png", png);
        RawDocument doc = reader.read(png.toByteArray(), "list.png", "image/png");
        assertThat(doc.format()).isEqualTo(RawDocument.Format.PNG);
        assertThat(doc.images().get(0).width()).isEqualTo(320);
        assertThat(doc.images().get(0).height()).isEqualTo(200);
        assertThat(doc.images().get(0).contentType()).isEqualTo("image/png");
        // WebP: lossy (VP8), lossless (VP8L) and extended (VP8X) headers.
        assertThat(ImageHeader.size(webp("VP8 ", new byte[]{0, 0, 0, (byte) 0x9D, 0x01, 0x2A, (byte) 0x40, 0x06, (byte) 0xB0, 0x04}),
                FileTypes.Type.WEBP)).containsExactly(1600, 1200);
        long bits = (1600 - 1) | (long) (1200 - 1) << 14;
        assertThat(ImageHeader.size(webp("VP8L", new byte[]{0x2F, (byte) bits, (byte) (bits >> 8), (byte) (bits >> 16), (byte) (bits >> 24), 0, 0, 0, 0, 0}),
                FileTypes.Type.WEBP)).containsExactly(1600, 1200);
        assertThat(ImageHeader.size(webp("VP8X", new byte[]{0, 0, 0, 0, (byte) 0x3F, 0x06, 0, (byte) 0xAF, 0x04, 0}),
                FileTypes.Type.WEBP)).containsExactly(1600, 1200);
        RawDocument w = reader.read(webp("VP8X", new byte[]{0, 0, 0, 0, (byte) 0x3F, 0x06, 0, (byte) 0xAF, 0x04, 0}), "a.webp", null);
        assertThat(w.format()).isEqualTo(RawDocument.Format.WEBP);
        assertThat(w.images().get(0).contentType()).isEqualTo("image/webp");
    }

    /** A WebP's first 30+ bytes: RIFF, size, WEBP, the chunk's name and size, then {@code body}. */
    private static byte[] webp(String chunk, byte[] body) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.writeBytes("RIFF".getBytes(StandardCharsets.US_ASCII));
        out.writeBytes(new byte[]{100, 0, 0, 0});
        out.writeBytes("WEBP".getBytes(StandardCharsets.US_ASCII));
        out.writeBytes(chunk.getBytes(StandardCharsets.US_ASCII));
        out.writeBytes(new byte[]{(byte) body.length, 0, 0, 0});
        out.writeBytes(body);
        out.writeBytes(new byte[16]);
        return out.toByteArray();
    }

    // ------------------------------------------------------------------ zips

    @Test
    void aZipWithAPdfAndAPhoto_readsThePdf_andSaysSo() {
        RawDocument doc = read("invoice-and-photo.zip");
        assertShape(doc);
        assertThat(doc.fileName()).isEqualTo("invoice-and-photo.zip");
        assertThat(doc.format()).isEqualTo(RawDocument.Format.PDF);
        assertThat(doc.kind()).isEqualTo(RawDocument.Kind.TEXT);
        assertThat(doc.tables().get(0).cells().get(0)).contains("Description of Goods");
        assertThat(doc.notes()).anyMatch(n -> n.startsWith("Read 'DDS-2289.pdf' from the zip; its other files are left out."));
        assertThat(doc.sha256()).as("the upload's hash, not the file's in it")
                .isEqualTo(UniversalFileReader.sha256(UniversalFixtures.read("invoice-and-photo.zip")));
    }

    @Test
    void aZipOfOnlyAPhoto_readsThePhoto_andAZipOfAnExcelFileReadsItFirst() {
        RawDocument photo = reader.read(UniversalFixtures.zipOf(Map.of("scan/IMG_2041.JPG", UniversalFixtures.billPhoto())), "p.zip", null);
        assertThat(photo.kind()).isEqualTo(RawDocument.Kind.IMAGE);
        assertThat(photo.notes()).containsExactly("Read 'IMG_2041.JPG' from the zip.");
        Map<String, byte[]> both = new LinkedHashMap<>();
        both.put("a.pdf", UniversalFixtures.tallyInvoice());
        both.put("parties.xlsx", UniversalFixtures.multiSheet());
        RawDocument excel = reader.read(UniversalFixtures.zipOf(both), "b.zip", null);
        assertThat(excel.format()).as("as the Tally path takes it: an Excel, CSV or .xml first").isEqualTo(RawDocument.Format.XLSX);
        RawDocument tally = reader.read(UniversalFixtures.zipOf(Map.of("Master.xml",
                "<ENVELOPE><BODY><DATA><TALLYMESSAGE></TALLYMESSAGE></DATA></BODY></ENVELOPE>".getBytes(StandardCharsets.UTF_8))), "t.zip", null);
        assertThat(tally.format()).isEqualTo(RawDocument.Format.TALLY_XML);
        assertThat(tally.tables()).isEmpty();
        assertThatThrownBy(() -> reader.read(UniversalFixtures.zipOf(Map.of("readme.doc", new byte[]{1, 2})), "c.zip", null))
                .isInstanceOf(ImportFileException.class).hasMessageContaining("no file to import");
        assertThatThrownBy(() -> reader.read(UniversalFixtures.zipOf(Map.of("inner.zip", UniversalFixtures.zipOf(Map.of()))), "d.zip", null))
                .isInstanceOf(ImportFileException.class);
    }

    @Test
    void tallyXml_isATextDocumentWithNoTables_inAnyEncoding() {
        String xml = "<ENVELOPE><BODY><IMPORTDATA><REQUESTDATA><TALLYMESSAGE><LEDGER NAME=\"Sharma\"/></TALLYMESSAGE>"
                + "</REQUESTDATA></IMPORTDATA></BODY></ENVELOPE>";
        RawDocument utf8 = reader.read(xml.getBytes(StandardCharsets.UTF_8), "Master.xml", "text/xml");
        assertThat(utf8.format()).isEqualTo(RawDocument.Format.TALLY_XML);
        assertThat(utf8.kind()).isEqualTo(RawDocument.Kind.TEXT);
        assertThat(utf8.tables()).isEmpty();
        ByteArrayOutputStream utf16 = new ByteArrayOutputStream();
        utf16.writeBytes(new byte[]{(byte) 0xFF, (byte) 0xFE});
        utf16.writeBytes(xml.getBytes(StandardCharsets.UTF_16LE));
        assertThat(reader.read(utf16.toByteArray(), "Master.txt", null).format()).isEqualTo(RawDocument.Format.TALLY_XML);
    }

    // ------------------------------------------------------------------ refused types

    @Test
    void typesNotTaken_areRefusedWithWhatToDo() {
        assertThatThrownBy(() -> reader.read(new byte[]{0, 0, 0, 0x18, 'f', 't', 'y', 'p', 'h', 'e', 'i', 'c', 0, 0, 0, 0}, "a.jpg", null))
                .isInstanceOf(ImportFileException.class).hasMessage(FileBytes.HEIC_PHOTO);
        assertThatThrownBy(() -> reader.read("GIF89a.....".getBytes(StandardCharsets.US_ASCII), "a.gif", null))
                .isInstanceOf(ImportFileException.class).hasMessageContaining("JPG or PNG");
        byte[] binary = new byte[300];
        for (int i = 0; i < binary.length; i++) binary[i] = (byte) (i * 7 + 3);
        assertThatThrownBy(() -> reader.read(binary, "data.bin", null))
                .isInstanceOf(ImportFileException.class).hasMessage(FileTypes.NOT_TAKEN);
        Map<String, byte[]> docx = new LinkedHashMap<>();
        docx.put("[Content_Types].xml", "<Types/>".getBytes(StandardCharsets.UTF_8));
        docx.put("word/document.xml", "<w:document/>".getBytes(StandardCharsets.UTF_8));
        assertThatThrownBy(() -> reader.read(UniversalFixtures.zipOf(docx), "list.xlsx", null))
                .isInstanceOf(ImportFileException.class).hasMessageContaining("Word and PowerPoint");
        assertThatThrownBy(() -> reader.read(ole2("WordDocument"), "old.xls", null))
                .isInstanceOf(ImportFileException.class).hasMessageContaining("isn't an Excel workbook");
        assertThatThrownBy(() -> reader.read("%PDF-1.4\nnot really a pdf at all".getBytes(StandardCharsets.US_ASCII), "x.pdf", null))
                .isInstanceOf(ImportFileException.class).hasMessage("This PDF couldn't be read. Check that it opens, or save the list"
                        + " as Excel or CSV and upload that.");
    }

    // ------------------------------------------------------------------ limits and bombs

    /** Bytes this thread has allocated so far. */
    private static long allocated() {
        return ((com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean()).getCurrentThreadAllocatedBytes();
    }

    @Test
    void anUploadOver10Mb_isRefusedBeforeItIsLookedAt() {
        assertThatThrownBy(() -> reader.read(new byte[RawDocument.MAX_BYTES + 1], "big.csv", null))
                .isInstanceOf(ImportFileException.class).hasMessage("Files up to 10 MB can be imported.");
    }

    @Test
    void zipBombs_areRefused_havingKeptLittle() throws Exception {
        // 30 MB of zeros, packed to some 30 KB.
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (ZipOutputStream z = new ZipOutputStream(out)) {
            z.setLevel(Deflater.BEST_COMPRESSION);
            z.putNextEntry(new ZipEntry("zeros.csv"));
            byte[] mb = new byte[(int) MB];
            for (int i = 0; i < 30; i++) z.write(mb);
            z.closeEntry();
        }
        assertThat(out.size()).isLessThan((int) MB);
        long before = allocated();
        assertThatThrownBy(() -> reader.read(out.toByteArray(), "bomb.zip", null))
                .isInstanceOf(ImportFileException.class).hasMessageContaining("too large once unpacked");
        assertThat(allocated() - before).as("bytes allocated").isLessThan(120 * MB);

        Map<String, byte[]> many = new LinkedHashMap<>();
        for (int i = 0; i <= ZipPick.MAX_ENTRIES; i++) many.put("f" + i + ".bin", new byte[0]);
        assertThatThrownBy(() -> reader.read(UniversalFixtures.zipOf(many), "many.zip", null))
                .isInstanceOf(ImportFileException.class).hasMessageContaining("more than 1000 files");
    }

    @Test
    void aPdfBomb_isRefused_havingUnpackedLittle() throws Exception {
        ByteArrayOutputStream spaces = new ByteArrayOutputStream();
        byte[] chunk = new byte[(int) MB];
        Arrays.fill(chunk, (byte) ' ');
        try (DeflaterOutputStream z = new DeflaterOutputStream(spaces, new Deflater(Deflater.BEST_COMPRESSION))) {
            for (int i = 0; i < 128; i++) z.write(chunk);
        }
        byte[] pdf = pdf(ascii("<< /Type /Catalog /Pages 2 0 R >>"), ascii("<< /Type /Pages /Kids [3 0 R] /Count 1 >>"),
                ascii("<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Contents 4 0 R >>"),
                stream("/Filter /FlateDecode", spaces.toByteArray()));
        long before = allocated();
        assertThatThrownBy(() -> reader.read(pdf, "bomb.pdf", null))
                .isInstanceOf(ImportFileException.class).hasMessageContaining("too large to read once unpacked");
        assertThat(allocated() - before).isLessThan(64 * MB);
    }

    @Test
    void imageBombs_areRefusedFromTheirHeader() {
        // A PNG whose header says 50,000 × 50,000 (2,500 MP): refused unread.
        byte[] png = new byte[64];
        System.arraycopy(new byte[]{(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A, 0, 0, 0, 13, 'I', 'H', 'D', 'R',
                0, 0, (byte) 0xC3, 0x50, 0, 0, (byte) 0xC3, 0x50}, 0, png, 0, 24);
        assertThatThrownBy(() -> reader.read(png, "huge.png", null)).isInstanceOf(ImportFileException.class)
                .hasMessage(ImageHeader.TOO_LARGE);
        // A JPEG whose frame says 65,000 × 65,000.
        byte[] jpeg = {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0, 0, 4, 0, 0, (byte) 0xFF, (byte) 0xC0, 0, 11, 8,
                (byte) 0xFD, (byte) 0xE8, (byte) 0xFD, (byte) 0xE8, 1, 1, 0x11, 0, (byte) 0xFF, (byte) 0xD9};
        assertThatThrownBy(() -> reader.read(jpeg, "huge.jpg", null)).isInstanceOf(ImportFileException.class)
                .hasMessage(ImageHeader.TOO_LARGE);
        // A JPEG start with no frame at all.
        assertThatThrownBy(() -> reader.read(new byte[]{(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xD9}, "cut.jpg", null))
                .isInstanceOf(ImportFileException.class).hasMessage(ImageHeader.UNREADABLE);
    }

    @Test
    void aScannedPageWithAHugeOrUnreadablePicture_isRefused_saveAsJpg() {
        // An image-only page whose picture says it is 20,000 × 20,000 (400 MP), packed as a few bytes.
        byte[] huge = pdf(ascii("<< /Type /Catalog /Pages 2 0 R >>"), ascii("<< /Type /Pages /Kids [3 0 R] /Count 1 >>"),
                ascii("<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Resources << /XObject << /Im1 5 0 R >> >> /Contents 4 0 R >>"),
                stream("", ascii("q 612 0 0 792 0 0 cm /Im1 Do Q")),
                stream("/Type /XObject /Subtype /Image /Width 20000 /Height 20000 /ColorSpace /DeviceGray /BitsPerComponent 8"
                        + " /Filter /FlateDecode", deflate(new byte[1000])));
        long before = allocated();
        assertThatThrownBy(() -> reader.read(huge, "huge-scan.pdf", null))
                .isInstanceOf(ImportFileException.class).hasMessage(PdfImportText.SAVE_AS_JPG);
        assertThat(allocated() - before).isLessThan(64 * MB);
        // A JPEG 2000 picture: no reader is installed for it.
        byte[] jpx = pdf(ascii("<< /Type /Catalog /Pages 2 0 R >>"), ascii("<< /Type /Pages /Kids [3 0 R] /Count 1 >>"),
                ascii("<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Resources << /XObject << /Im1 5 0 R >> >> /Contents 4 0 R >>"),
                stream("", ascii("q 612 0 0 792 0 0 cm /Im1 Do Q")),
                stream("/Type /XObject /Subtype /Image /Width 100 /Height 100 /Filter /JPXDecode", new byte[64]));
        assertThatThrownBy(() -> reader.read(jpx, "jpx-scan.pdf", null))
                .isInstanceOf(ImportFileException.class).hasMessage(PdfImportText.SAVE_AS_JPG);
        // A fax picture whose rows and columns say 40,000 × 40,000, inside a 100 × 100 picture.
        byte[] fax = pdf(ascii("<< /Type /Catalog /Pages 2 0 R >>"), ascii("<< /Type /Pages /Kids [3 0 R] /Count 1 >>"),
                ascii("<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Resources << /XObject << /Im1 5 0 R >> >> /Contents 4 0 R >>"),
                stream("", ascii("q 612 0 0 792 0 0 cm /Im1 Do Q")),
                stream("/Type /XObject /Subtype /Image /Width 100 /Height 100 /BitsPerComponent 1 /ColorSpace /DeviceGray"
                        + " /Filter /CCITTFaxDecode /DecodeParms << /K -1 /Columns 40000 /Rows 40000 >>", new byte[64]));
        before = allocated();
        assertThatThrownBy(() -> reader.read(fax, "fax-scan.pdf", null))
                .isInstanceOf(ImportFileException.class).hasMessage(PdfImportText.SAVE_AS_JPG);
        assertThat(allocated() - before).isLessThan(64 * MB);
    }

    @Test
    void drawingPages_stopsAtItsTimeLimit() {
        assertThatThrownBy(() -> PdfImportText.render(UniversalFixtures.read("scanned-invoice.pdf"), 5, 150, 2400, 0))
                .isInstanceOf(ImportFileException.class).hasMessage(PdfImportText.TOO_SLOW);
    }

    @Test
    void anXlsxThatUnpacksPastTheLimit_isRefused() throws Exception {
        // A real workbook with one extra part of 120 MB of zeros, packed small.
        Map<String, byte[]> parts = new LinkedHashMap<>();
        try (java.util.zip.ZipInputStream in = new java.util.zip.ZipInputStream(new ByteArrayInputStream(UniversalFixtures.multiSheet()))) {
            ZipEntry e;
            while ((e = in.getNextEntry()) != null) parts.put(e.getName(), in.readAllBytes());
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (ZipOutputStream z = new ZipOutputStream(out)) {
            z.setLevel(Deflater.BEST_COMPRESSION);
            for (Map.Entry<String, byte[]> p : parts.entrySet()) {
                z.putNextEntry(new ZipEntry(p.getKey()));
                z.write(p.getValue());
                z.closeEntry();
            }
            z.putNextEntry(new ZipEntry("xl/media/padding.bin"));
            byte[] mb = new byte[(int) MB];
            for (int i = 0; i < 120; i++) z.write(mb);
            z.closeEntry();
        }
        assertThat(out.size()).isLessThan(RawDocument.MAX_BYTES);
        assertThatThrownBy(() -> reader.read(out.toByteArray(), "padded.xlsx", null))
                .isInstanceOf(ImportFileException.class).hasMessageContaining("too large");
    }

    // ------------------------------------------------------------------ helpers

    private static byte[] ole2(String... entries) throws IOException {
        try (org.apache.poi.poifs.filesystem.POIFSFileSystem fs = new org.apache.poi.poifs.filesystem.POIFSFileSystem()) {
            for (String e : entries) fs.createDocument(new ByteArrayInputStream(new byte[]{1, 2, 3}), e);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            fs.writeFilesystem(out);
            return out.toByteArray();
        }
    }

    private static double darkShare(BufferedImage image) {
        long dark = 0;
        for (int y = 0; y < image.getHeight(); y += 2) {
            for (int x = 0; x < image.getWidth(); x += 2) {
                int rgb = image.getRGB(x, y);
                int lum = ((rgb >> 16 & 0xFF) + (rgb >> 8 & 0xFF) + (rgb & 0xFF)) / 3;
                if (lum < 100) dark++;
            }
        }
        return dark / (double) (image.getWidth() / 2 * (image.getHeight() / 2));
    }

    private static byte[] ascii(String s) {
        return s.getBytes(StandardCharsets.ISO_8859_1);
    }

    private static byte[] deflate(byte[] data) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (DeflaterOutputStream z = new DeflaterOutputStream(out)) {
            z.write(data);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        return out.toByteArray();
    }

    private static byte[] stream(String dictionary, byte[] data) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.writeBytes(ascii("<< " + dictionary + " /Length " + data.length + " >>\nstream\n"));
        out.writeBytes(data);
        out.writeBytes(ascii("\nendstream"));
        return out.toByteArray();
    }

    /** A PDF of the objects given, numbered from 1 (the first is the catalog). */
    private static byte[] pdf(byte[]... objects) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.writeBytes(ascii("%PDF-1.4\n"));
        int[] offsets = new int[objects.length];
        for (int i = 0; i < objects.length; i++) {
            offsets[i] = out.size();
            out.writeBytes(ascii((i + 1) + " 0 obj\n"));
            out.writeBytes(objects[i]);
            out.writeBytes(ascii("\nendobj\n"));
        }
        int xref = out.size();
        out.writeBytes(ascii("xref\n0 " + (objects.length + 1) + "\n0000000000 65535 f \n"));
        for (int offset : offsets) out.writeBytes(ascii(String.format("%010d 00000 n \n", offset)));
        out.writeBytes(ascii("trailer\n<< /Size " + (objects.length + 1) + " /Root 1 0 R >>\nstartxref\n" + xref + "\n%%EOF\n"));
        return out.toByteArray();
    }
}
