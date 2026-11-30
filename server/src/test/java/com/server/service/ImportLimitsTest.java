package com.server.service;

import com.server.dto.importer.ImportParty;
import com.server.dto.importer.ImportPreview;
import com.server.dto.importer.ImportProblem;
import com.server.exception.BadRequestException;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.poi.hssf.usermodel.HSSFWorkbook;
import org.apache.poi.poifs.filesystem.POIFSFileSystem;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.management.ManagementFactory;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.atomic.AtomicLong;
import java.util.zip.Deflater;
import java.util.zip.DeflaterOutputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The import readers' limits (security review of 30 Oct 2026: S-H1 to S-H4, S-M11, S-M24), each
 * against a small crafted file built here: a hostile file is refused with a message a trader can
 * act on, or read only so far, and the memory and time it costs stay small. Plain unit tests: no
 * server, no database.
 */
class ImportLimitsTest {

    private static final long MB = 1024L * 1024;

    /** Bytes this thread has allocated so far. */
    private static long allocated() {
        return ((com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean()).getCurrentThreadAllocatedBytes();
    }

    private static byte[] ascii(String s) {
        return s.getBytes(StandardCharsets.ISO_8859_1);
    }

    // ------------------------------------------------------------------ S-H1: PDF

    /** {@code size} bytes of spaces, deflated: what a FlateDecode stream of that many spaces holds. */
    private static byte[] deflatedSpaces(long size) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] chunk = new byte[(int) MB];
        Arrays.fill(chunk, (byte) ' ');
        try (DeflaterOutputStream z = new DeflaterOutputStream(out, new Deflater(Deflater.BEST_COMPRESSION))) {
            for (long left = size; left > 0; left -= chunk.length) z.write(chunk, 0, (int) Math.min(chunk.length, left));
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

    /** A PDF of the objects given, numbered from 1 (the first is the catalog), with a plain cross-reference table. */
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

    /** A one-page PDF whose page's text is the stream given (objects 1 to 5: catalog, pages, page, contents, font). */
    private static byte[] onePage(byte[] contents) {
        return pdf(ascii("<< /Type /Catalog /Pages 2 0 R >>"),
                ascii("<< /Type /Pages /Kids [3 0 R] /Count 1 >>"),
                ascii("<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Resources << /Font << /F1 5 0 R >> >> /Contents 4 0 R >>"),
                contents,
                ascii("<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>"));
    }

    private static MockMultipartFile pdfFile(byte[] bytes) {
        return new MockMultipartFile("file", "list.pdf", "application/pdf", bytes);
    }

    /** Refused with {@code message}, having allocated well under what the PDF unpacks to. */
    private static void assertRefusedSmall(byte[] pdf, String message) {
        long before = allocated();
        assertThatThrownBy(() -> PdfImportText.lines(pdfFile(pdf)))
                .isInstanceOf(BadRequestException.class).hasMessageContaining(message);
        long used = allocated() - before;
        System.out.printf("[ImportLimits] PDF of %,d bytes refused, %,d bytes allocated%n", pdf.length, used);
        assertThat(used).as("bytes allocated reading the PDF").isLessThan(64 * MB);
    }

    @Test
    void aRealPdf_isStillRead_andPdfboxStillWritesPdfs() throws Exception {
        PdfImportText.tooLongRow("x"); // the filters are capped once this class is loaded
        byte[] bytes;
        try (PDDocument doc = new PDDocument()) {
            PDPage page = new PDPage();
            doc.addPage(page);
            try (PDPageContentStream text = new PDPageContentStream(doc, page)) { // compressed: written through the filters
                text.beginText();
                text.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 12);
                text.newLineAtOffset(72, 720);
                text.showText("1  Sharma Traders  9876543210  Indore  4,500.00 Dr");
                text.endText();
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            doc.save(out);
            bytes = out.toByteArray();
        }
        assertThat(String.join("\n", PdfImportText.lines(pdfFile(bytes)))).contains("Sharma Traders");
        // Outside an import the filters are PDFBox's own, with no limits.
        try (PDDocument doc = Loader.loadPDF(bytes)) {
            assertThat(new PDFTextStripper().getText(doc)).contains("Sharma Traders");
        }
        assertThat(String.join("\n", PdfImportText.lines(pdfFile(onePage(stream("",
                ascii("BT /F1 12 Tf 72 720 Td (2  Gupta Stores  9812345678) Tj ET"))))))).contains("Gupta Stores");
    }

    /**
     * V-H1: 128 MB of spaces in one page's text, deflated to about 130 KB. Written as a list of
     * filters, PDFBox held all 128 MB in memory; written as the one name, it read them all as it
     * unpacked them (memory kept small, time not). Both are refused having unpacked little.
     */
    @Test
    void aPageThatUnpacksToHundredsOfMb_isRefused_havingUnpackedLittle() throws Exception {
        byte[] spaces = deflatedSpaces(128 * MB);
        assertThat(spaces.length).isLessThan((int) MB);
        assertRefusedSmall(onePage(stream("/Filter [/FlateDecode]", spaces)), "too large to read once unpacked");
        assertRefusedSmall(onePage(stream("/Filter /FlateDecode", spaces)), "too large to read once unpacked");
    }

    /** A cross-reference stream PDFBox unpacks as it opens the file, before any page is read. */
    @Test
    void aCrossReferenceStreamBomb_isRefused_asTheFileOpens() throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.writeBytes(ascii("%PDF-1.5\n"));
        out.writeBytes(ascii("1 0 obj\n<< /Type /Catalog /Pages 2 0 R >>\nendobj\n"));
        out.writeBytes(ascii("2 0 obj\n<< /Type /Pages /Kids [3 0 R] /Count 1 >>\nendobj\n"));
        out.writeBytes(ascii("3 0 obj\n<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] >>\nendobj\n"));
        int xref = out.size();
        out.writeBytes(ascii("4 0 obj\n"));
        out.writeBytes(stream("/Type /XRef /Size 5 /W [1 4 2] /Root 1 0 R /Filter /FlateDecode", deflatedSpaces(64 * MB)));
        out.writeBytes(ascii("\nendobj\nstartxref\n" + xref + "\n%%EOF\n"));
        assertRefusedSmall(out.toByteArray(), "too large to read once unpacked");
    }

    /**
     * Text is never read from a picture, and a picture's filter sizes what it makes from the file
     * (here 40,000 x 40,000 dots: 200 MB at once). One where text should be is refused unread.
     */
    @Test
    void aPictureFilterOnAPage_isRefused_unread() {
        byte[] pdf = onePage(stream("/Filter /CCITTFaxDecode /DecodeParms << /K -1 /Columns 40000 /Rows 40000 >>", new byte[64]));
        assertRefusedSmall(pdf, "too large to read once unpacked");
    }

    /** A predictor's rows are made room for before anything is unpacked: two of 100 MB here. */
    @Test
    void aPredictorWithHugeRows_isRefused_unread() throws Exception {
        byte[] pdf = onePage(stream("/Filter [/FlateDecode] /DecodeParms [<< /Predictor 12 /Columns 100000000 >>]",
                deflatedSpaces(1000)));
        assertRefusedSmall(pdf, "too large to read once unpacked");
    }

    /** PDFBox lists every page before reading the first: a tree naming one page 2,001 times is refused first. */
    @Test
    void morePagesThanAnImportReads_areRefused() {
        StringBuilder kids = new StringBuilder();
        for (int i = 0; i <= PdfImportText.MAX_PAGES; i++) kids.append("3 0 R ");
        byte[] pdf = pdf(ascii("<< /Type /Catalog /Pages 2 0 R >>"),
                ascii("<< /Type /Pages /Kids [" + kids + "] /Count " + (PdfImportText.MAX_PAGES + 1) + " >>"),
                ascii("<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] >>"));
        assertThatThrownBy(() -> PdfImportText.lines(pdfFile(pdf)))
                .isInstanceOf(BadRequestException.class).hasMessageContaining("more than 2000 pages");
    }

    // ------------------------------------------------------------------ S-H2: OLE2 spreadsheets

    /** An OLE2 document holding the streams named, a few bytes each. */
    private static byte[] ole2(String... entries) throws IOException {
        try (POIFSFileSystem fs = new POIFSFileSystem()) {
            for (String entry : entries) fs.createDocument(new ByteArrayInputStream(new byte[512]), entry);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            fs.writeFilesystem(out);
            return out.toByteArray();
        }
    }

    private static String onlyProblem(SpreadsheetRows.Sheet sheet) {
        assertThat(sheet.rows()).isEmpty();
        assertThat(sheet.problems()).singleElement().satisfies(p -> assertThat(p.skipped()).isTrue());
        return sheet.problems().get(0).message();
    }

    /**
     * V-H2: an encrypted package makes POI hash its default password as many times as the file
     * asks (minutes of a core); an .xlsx wrapped in OLE2 was read whole, past the .xlsx limits.
     * Both are refused before POI reads them, whatever the case of the names.
     */
    @Test
    void encryptedOrWrappedOle2Files_areRefused_beforePoiReadsThem() throws Exception {
        long t0 = System.nanoTime();
        assertThat(onlyProblem(SpreadsheetRows.excel(ole2("EncryptionInfo", "EncryptedPackage")))).contains("password-protected");
        assertThat(onlyProblem(SpreadsheetRows.excel(ole2("encryptedpackage")))).contains("password-protected");
        assertThat(onlyProblem(SpreadsheetRows.excel(ole2("Workbook", "ENCRYPTIONINFO")))).contains("password-protected");
        assertThat(onlyProblem(SpreadsheetRows.excel(ole2("Package")))).contains("saved inside another document");
        assertThat(onlyProblem(SpreadsheetRows.excel(ole2("WordDocument")))).contains("couldn't be opened");
        assertThat((System.nanoTime() - t0) / 1_000_000).as("ms").isLessThan(5_000);
    }

    // ------------------------------------------------------------------ S-H4: .xls and CSV

    private static byte[] xls(int rows, int column, String text) throws IOException {
        try (HSSFWorkbook book = new HSSFWorkbook()) {
            Sheet sheet = book.createSheet("List");
            for (int r = 0; r < rows; r++) {
                Row row = sheet.createRow(r);
                row.createCell(column).setCellValue(text);
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            book.write(out);
            return out.toByteArray();
        }
    }

    /**
     * Earlier finding (c): one long shared string used by 20,000 cells was copied for each (a
     * 400 KB .xls held about 80 MB). It is cut once, and the characters kept stop at MAX_TEXT.
     */
    @Test
    void anXlsSharedStringUsedByManyCells_isCutOnce_andCountedAgainstTheTextLimit() throws Exception {
        byte[] file = xls(20_000, 0, "x".repeat(30_000));
        assertThat(file.length).isLessThan(SpreadsheetRows.MAX_XLS_BYTES);
        SpreadsheetRows.Sheet sheet = SpreadsheetRows.excel(file);
        List<List<String>> rows = sheet.rows();
        assertThat(rows).hasSize(SpreadsheetRows.MAX_TEXT / SpreadsheetRows.MAX_CELL);
        assertThat(rows.get(0).get(0)).hasSize(SpreadsheetRows.MAX_CELL).isSameAs(rows.get(4_999).get(0));
        assertThat(sheet.problems()).anySatisfy(p -> assertThat(p.message()).contains("Only the first 5000 rows are read"));
    }

    /** Cells counted as kept, empty ones included: 20,000 rows reaching column 60 is 1.2 million. */
    @Test
    void anXlsOfMoreCellsThanAnImportTakes_isReadOnlySoFar() throws Exception {
        SpreadsheetRows.Sheet sheet = SpreadsheetRows.excel(xls(20_000, SpreadsheetRows.MAX_COLUMNS - 1, "z"));
        assertThat(sheet.rows()).hasSize(SpreadsheetRows.MAX_CELLS / SpreadsheetRows.MAX_COLUMNS);
        assertThat(sheet.problems()).anySatisfy(p -> assertThat(p.message()).contains("1000000 cells"));
    }

    /** The Busy/Tally CSV reader: 20,000 rows of 60 empty cells (1.2 MB) are read only up to MAX_CELLS. */
    @Test
    void aCsvOfMoreCellsThanAnImportTakes_isReadOnlySoFar() {
        String row = ",".repeat(SpreadsheetRows.MAX_COLUMNS - 1) + "\n";
        SpreadsheetRows.Sheet sheet = SpreadsheetRows.csv(ascii(row.repeat(20_000)));
        assertThat(sheet.rows()).hasSize(SpreadsheetRows.MAX_CELLS / SpreadsheetRows.MAX_COLUMNS);
        assertThat(sheet.problems()).anySatisfy(p -> assertThat(p.message()).contains("1000000 cells"));
    }

    /** A MultipartFile that counts the bytes read from it. */
    private static MockMultipartFile counted(byte[] bytes, AtomicLong read) {
        return new MockMultipartFile("file", "list.csv", "text/csv", bytes) {
            @Override
            public InputStream getInputStream() {
                return new FilterInputStream(new ByteArrayInputStream(bytes)) {
                    @Override
                    public int read() throws IOException {
                        int b = super.read();
                        if (b >= 0) read.incrementAndGet();
                        return b;
                    }

                    @Override
                    public int read(byte[] b, int off, int len) throws IOException {
                        int n = super.read(b, off, len);
                        if (n > 0) read.addAndGet(n);
                        return n;
                    }
                };
            }
        };
    }

    // ------------------------------------------------------------------ S-H3: Tally XML and ImportValues

    private final TallyXmlReader tally = new TallyXmlReader();

    private static String ledger(String name, String inside) {
        return "<LEDGER NAME=\"" + name + "\"><PARENT>Sundry Debtors</PARENT>" + inside + "</LEDGER>";
    }

    private ImportPreview tally(String masters) {
        return tally.read(ascii("<ENVELOPE><BODY><DATA>" + masters + "</DATA></BODY></ENVELOPE>"), "Master.xml");
    }

    /** Earlier finding (d): a master's tree is held while it's read; one of 60,000 elements is left out, the rest is read. */
    @Test
    void aTallyMasterOfTooManyElements_isLeftOut_andTheRestIsRead() {
        ImportPreview p = tally(ledger("Huge", "<A/>".repeat(60_000)) + ledger("Sharma Traders", "<LEDGERMOBILE>9876543210</LEDGERMOBILE>"));
        assertThat(p.customers()).extracting(ImportParty::name).containsExactly("Sharma Traders");
        assertThat(p.problems()).anySatisfy(pr -> {
            assertThat(pr.where()).startsWith("Ledger 'Huge'");
            // Safe messages (4 Nov 2026): only the XML reader's own words reach the page; the limit is "damaged".
            assertThat(pr.message()).contains("couldn't be read");
            assertThat(pr.skipped()).isTrue();
        });
    }

    @Test
    void aTallyFileOfTooManyMastersOrElements_isRefused() {
        ImportPreview masters = tally("<UNIT NAME=\"Nos\"></UNIT>".repeat(TallyXmlReader.MAX_MASTERS + 1));
        assertThat(masters.problems()).singleElement().satisfies(pr -> {
            assertThat(pr.where()).isEqualTo("File");
            assertThat(pr.message()).contains("more than 100000 masters");
        });

        // 61 masters of 50,000 elements and attributes each (the ledger, its NAME and PARENT, and
        // the rest): each within its own limit, over 3 million in all.
        String big = ledger("L", "<A/>".repeat(TallyXmlReader.MAX_MASTER_NODES - 3));
        ImportPreview nodes = tally(big.repeat(TallyXmlReader.MAX_NODES / TallyXmlReader.MAX_MASTER_NODES + 1));
        assertThat(nodes.problems()).singleElement().satisfies(pr -> assertThat(pr.message()).contains("XML elements"));
        assertThat(nodes.customers()).isEmpty();
    }

    /** Earlier finding (e): a field is kept to MAX_CELL characters, and a number of 100,000 digits is never parsed. */
    @Test
    void longTallyFields_areCut_andLongNumbersAreNotParsed() {
        long t0 = System.nanoTime();
        ImportPreview p = tally("<LEDGER><NAME>Long " + "n".repeat(100_000) + "</NAME><PARENT>Sundry Debtors</PARENT>"
                + "<OPENINGBALANCE>-" + "9".repeat(100_000) + "</OPENINGBALANCE><ADDRESS.LIST><ADDRESS>"
                + "Main Road ".repeat(10_000) + "</ADDRESS><ADDRESS>Indore</ADDRESS></ADDRESS.LIST></LEDGER>");
        assertThat((System.nanoTime() - t0) / 1_000_000).as("ms").isLessThan(5_000);
        ImportParty party = p.customers().get(0);
        assertThat(party.name()).hasSize(150);
        assertThat(party.openingDue()).isZero();
        assertThat(party.city()).isEqualTo("Indore");
        assertThat(party.notes()).startsWith("Address: Main Road").hasSizeLessThanOrEqualTo(1000);
        assertThat(p.problems()).extracting(ImportProblem::message)
                .anySatisfy(m -> assertThat(m).contains("opening balance").contains("couldn't be read"));
    }

    @Test
    void importValues_readNoNumberLongerThanTheLimit() {
        String digits = "9".repeat(100_000);
        long t0 = System.nanoTime();
        assertThat(ImportValues.number(digits)).isNull();
        assertThat(ImportValues.amount("Rs. " + digits + " Dr")).isNull();
        assertThat(ImportValues.rate(digits + "/Nos")).isNull();
        assertThat(ImportValues.compound("Box of " + digits + " Nos")).isNull();
        assertThat((System.nanoTime() - t0) / 1_000_000).as("ms").isLessThan(1_000);
        // Real values are as before.
        assertThat(ImportValues.number("1,23,45,67,890.1234")).isEqualByComparingTo("1234567890.1234");
        assertThat(ImportValues.amount("-₹ 1,234.50 Cr").value()).isEqualByComparingTo("-1234.50");
        assertThat(ImportValues.compound("Box of 12 Nos").per()).isEqualByComparingTo("12");
    }

    // ------------------------------------------------------------------ S-M11: headings

    /** V-M5: 40 rows of 60 cells full of "(" took about 10 s to look for headings in; now a long cell is no heading. */
    @Test
    void cellsFullOfBrackets_takeNoTimeToLookForHeadingsIn() {
        List<String> row = java.util.Collections.nCopies(SpreadsheetRows.MAX_COLUMNS, "(".repeat(SpreadsheetRows.MAX_CELL));
        List<List<String>> rows = new java.util.ArrayList<>(java.util.Collections.nCopies(40, row));
        rows.add(List.of("Account Name", "Mobile (WhatsApp)"));
        rows.add(List.of("Sharma Traders", "9876543210"));
        long t0 = System.nanoTime();
        ImportPreview p = new SpreadsheetImportReader().read(rows.subList(38, rows.size()), List.of(), "CSV", "list.csv",
                ImportService.Section.CUSTOMERS);
        new SpreadsheetImportReader().read(rows, List.of(), "CSV", "list.csv", ImportService.Section.CUSTOMERS);
        assertThat((System.nanoTime() - t0) / 1_000_000).as("ms").isLessThan(1_000);
        assertThat(p.customers()).extracting(ImportParty::name).containsExactly("Sharma Traders");
        assertThat(p.customers().get(0).phone()).isEqualTo("9876543210");
    }

    // ------------------------------------------------------------------ S-M24: content types

    private static final String MAIN = "http://schemas.openxmlformats.org/spreadsheetml/2006/main";
    private static final String REL = "http://schemas.openxmlformats.org/officeDocument/2006/relationships";
    private static final String TYPES = "http://schemas.openxmlformats.org/package/2006/content-types";
    private static final String CT = "application/vnd.openxmlformats-officedocument.spreadsheetml.";

    private static byte[] zip(Map<String, String> parts) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(bytes)) {
            for (Map.Entry<String, String> p : parts.entrySet()) {
                zip.putNextEntry(new ZipEntry(p.getKey()));
                zip.write(p.getValue().getBytes(StandardCharsets.UTF_8));
                zip.closeEntry();
            }
        }
        return bytes.toByteArray();
    }

    /**
     * Earlier finding (b): an Override on the root element of [Content_Types].xml, which POI never
     * reads, made the check take styles.xml for a sheet (streamed, not counted), while POI took it
     * for the styles (by the Default for .xml) and read 5 MB of it whole. It is now counted.
     */
    @Test
    void anOverrideOnTheContentTypesRoot_isIgnored_asPoiIgnoresIt() throws Exception {
        StringBuilder filler = new StringBuilder();
        Random random = new Random(7);
        while (filler.length() < 5 * MB) filler.append("<!--").append(100_000 + random.nextInt(900_000)).append("-->");
        Map<String, String> parts = new LinkedHashMap<>();
        parts.put("[Content_Types].xml", "<Override xmlns=\"" + TYPES + "\" PartName=\"/xl/styles.xml\" ContentType=\""
                + CT + "worksheet+xml\">"
                + "<Default Extension=\"rels\" ContentType=\"application/vnd.openxmlformats-package.relationships+xml\"/>"
                + "<Default Extension=\"xml\" ContentType=\"" + CT + "styles+xml\"/>"
                + "<Override PartName=\"/xl/workbook.xml\" ContentType=\"" + CT + "sheet.main+xml\"/>"
                + "<Override PartName=\"/xl/worksheets/sheet1.xml\" ContentType=\"" + CT + "worksheet+xml\"/>"
                + "</Override>");
        parts.put("_rels/.rels", "<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\">"
                + "<Relationship Id=\"rId1\" Type=\"" + REL + "/officeDocument\" Target=\"xl/workbook.xml\"/></Relationships>");
        parts.put("xl/workbook.xml", "<workbook xmlns=\"" + MAIN + "\" xmlns:r=\"" + REL + "\"><sheets>"
                + "<sheet name=\"List\" sheetId=\"1\" r:id=\"rId1\"/></sheets></workbook>");
        parts.put("xl/_rels/workbook.xml.rels", "<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\">"
                + "<Relationship Id=\"rId1\" Type=\"" + REL + "/worksheet\" Target=\"worksheets/sheet1.xml\"/>"
                + "<Relationship Id=\"rId2\" Type=\"" + REL + "/styles\" Target=\"styles.xml\"/></Relationships>");
        parts.put("xl/worksheets/sheet1.xml", "<worksheet xmlns=\"" + MAIN + "\"><sheetData><row r=\"1\"><c r=\"A1\" t=\"inlineStr\">"
                + "<is><t>Name</t></is></c></row></sheetData></worksheet>");
        parts.put("xl/styles.xml", "<styleSheet xmlns=\"" + MAIN + "\">" + filler + "</styleSheet>");
        assertThat(onlyProblem(SpreadsheetRows.excel(zip(parts)))).contains("too much besides its rows");
    }
}
