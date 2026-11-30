package com.server.importing.read;

import com.server.importing.RawDocument;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Arrays;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * A text PDF's text (what the documents AI reads) keeps its column layout (22 Nov 2026): a bill
 * row with an empty cell ("3 NESCAFE CLASSIC JAR 50G 21011110 06/26 31.12.2026", no Batch) read
 * as cells a tab apart looked shifted, and Sarvam put the Mfg date into Batch. Now each cell
 * starts under its heading, so the empty Batch stays visibly empty.
 */
class PdfLayoutTextTest {

    private static final PDType1Font FONT = new PDType1Font(Standard14Fonts.FontName.HELVETICA);
    private static final float[] X = {30, 50, 200, 260, 330, 390, 460, 510};
    private static final String[] HEADINGS = {"Sr", "Item", "HSN", "Batch", "Mfg", "Exp", "Qty", "Amount"};
    private static final String[][] ROWS = {
            {"1", "MAGGI NOODLES 70G", "19023010", "B2231", "05/26", "30.11.2026", "24", "336.00"},
            {"2", "TATA SALT 1KG", "25010020", "T9912", "04/26", "31.03.2027", "10", "280.00"},
            {"3", "NESCAFE CLASSIC JAR 50G", "21011110", "", "06/26", "31.12.2026", "6", "1,770.00"},
            {"4", "PARLE G 100G", "19053100", "P0045", "07/26", "31.01.2027", "48", "432.00"},
    };

    private final UniversalFileReader reader = new UniversalFileReader();

    @Test
    void anEmptyCellStaysEmptyAndTheNextCellsStayUnderTheirHeadings() throws IOException {
        RawDocument doc = reader.read(bill(), "bill.pdf", "application/pdf");
        List<String> lines = Arrays.asList(doc.text().split("\n"));
        String heading = line(lines, "Batch");
        String nescafe = line(lines, "NESCAFE");

        // The row with no Batch: its Mfg and Exp start where their headings start, not right after HSN.
        assertThat(nescafe.indexOf("06/26")).as(heading + "\n" + nescafe).isEqualTo(heading.indexOf("Mfg"));
        assertThat(nescafe.indexOf("31.12.2026")).as(heading + "\n" + nescafe).isEqualTo(heading.indexOf("Exp"));
        assertThat(nescafe.indexOf("1,770.00")).isEqualTo(heading.indexOf("Amount"));
        // The Batch column in that row is blank.
        int batch = heading.indexOf("Batch");
        assertThat(nescafe.substring(batch, heading.indexOf("Mfg"))).isBlank();
        // A full row's cells sit under their headings too.
        String maggi = line(lines, "MAGGI");
        for (int c = 0; c < HEADINGS.length; c++) {
            assertThat(maggi.indexOf(ROWS[0][c], c == 0 ? 0 : 1)).as(HEADINGS[c]).isEqualTo(heading.indexOf(HEADINGS[c]));
        }
        // One bill line per text line, and no tabs: the gaps are spaces.
        assertThat(lines.stream().filter(l -> l.contains("NESCAFE"))).hasSize(1);
        assertThat(doc.text()).doesNotContain("\t");
    }

    @Test
    void theTextStaysSmall() throws IOException {
        RawDocument doc = reader.read(bill(), "bill.pdf", "application/pdf");
        for (String l : doc.text().split("\n")) {
            assertThat(l.length()).as(l).isLessThanOrEqualTo(200);
            assertThat(l).doesNotEndWith(" ");
        }
        // The page's left margin isn't written as spaces: the headings start the line.
        assertThat(line(Arrays.asList(doc.text().split("\n")), "Batch")).startsWith("Sr ");
    }

    private static String line(List<String> lines, String word) {
        return lines.stream().filter(l -> l.contains(word)).findFirst().orElseThrow(() -> new AssertionError(word + " not in " + lines));
    }

    /** A one-page bill: a title, the headings, four rows (row 3 has no Batch) and a total. */
    private static byte[] bill() throws IOException {
        try (PDDocument doc = new PDDocument(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            PDPage page = new PDPage(PDRectangle.A4);
            doc.addPage(page);
            try (PDPageContentStream cs = new PDPageContentStream(doc, page)) {
                text(cs, 30, 800, "SHREE GANESH DISTRIBUTORS");
                text(cs, 30, 788, "Tax Invoice No 1182 Date 20.11.2026");
                float y = 760;
                for (int c = 0; c < HEADINGS.length; c++) text(cs, X[c], y, HEADINGS[c]);
                for (String[] row : ROWS) {
                    y -= 14;
                    for (int c = 0; c < row.length; c++) if (!row[c].isEmpty()) text(cs, X[c], y, row[c]);
                }
                text(cs, 390, y - 20, "Total");
                text(cs, 510, y - 20, "2,818.00");
            }
            doc.save(out);
            return out.toByteArray();
        }
    }

    private static void text(PDPageContentStream cs, float x, float y, String s) throws IOException {
        cs.beginText();
        cs.setFont(FONT, 8);
        cs.newLineAtOffset(x, y);
        cs.showText(s);
        cs.endText();
    }
}
