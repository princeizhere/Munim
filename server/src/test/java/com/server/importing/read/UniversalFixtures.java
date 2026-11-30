package com.server.importing.read;

import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.apache.pdfbox.pdmodel.graphics.image.CCITTFactory;
import org.apache.pdfbox.pdmodel.graphics.image.JPEGFactory;
import org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject;
import org.apache.poi.hssf.usermodel.HSSFWorkbook;
import org.apache.poi.poifs.crypt.EncryptionInfo;
import org.apache.poi.poifs.crypt.EncryptionMode;
import org.apache.poi.poifs.crypt.Encryptor;
import org.apache.poi.poifs.filesystem.POIFSFileSystem;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellStyle;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.ss.util.CellRangeAddress;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * The universal import's reader fixtures (Task A), built here so they can be made again, and
 * written to {@code src/test/resources/imports/universal/} by {@link UniversalFixturesWriter}. Every
 * firm, party and item in them is made up. The tests read the written files.
 */
final class UniversalFixtures {

    static {
        System.setProperty("java.awt.headless", "true");
    }

    private UniversalFixtures() {
    }

    /** Every fixture by its file name. */
    static Map<String, byte[]> all() {
        Map<String, byte[]> files = new LinkedHashMap<>();
        files.put("busy-stock-status.xlsx", busyStockStatus());
        files.put("multi-sheet-parties.xlsx", multiSheet());
        files.put("old-format-items.xls", oldFormat());
        files.put("numbers-as-text-and-dates.xlsx", numbersAndDates());
        files.put("no-rows.xlsx", noRows());
        files.put("password-protected.xlsx", passwordProtected());
        files.put("utf16-parties.tsv", utf16Tsv());
        files.put("windows-1252-semicolon.csv", windows1252());
        files.put("hindi-headings-bom.csv", hindiBom());
        files.put("quoted-multiline.csv", quotedMultiline());
        files.put("pipe-separated.txt", pipeSeparated());
        files.put("fixed-width-report.txt", fixedWidth());
        files.put("web-page-export.xls", webPage());
        files.put("tally-invoice-dds-2289.pdf", tallyInvoice());
        files.put("tallyprime-tax-invoice.pdf", tallyPrimeInvoice());
        files.put("scanned-invoice.pdf", scannedInvoice());
        files.put("kruti-dev-price-list.pdf", krutiDevPriceList());
        files.put("dues-blank-mobile.pdf", duesBlankMobile());
        files.put("customers-blank-city.pdf", customersBlankCity());
        files.put("bill-photo.jpg", billPhoto());
        files.put("invoice-and-photo.zip", zip(Map.of()));
        files.put("bill-photo-really-jpg.pdf", billPhoto());
        files.put("parties-really-xlsx.csv", multiSheet());
        files.put("empty.csv", new byte[0]);
        return files;
    }

    // ------------------------------------------------------------------ Excel

    /**
     * A Busy "Stock Status" export: firm name, report name and date as merged title rows, a blank
     * row, two-row merged headings ("Opening" over "Qty | Value"), an empty spacer column, a group
     * heading row, numbers with formats (a unit in the format, Indian grouping), and a Total row.
     */
    static byte[] busyStockStatus() {
        try (XSSFWorkbook wb = new XSSFWorkbook()) {
            Sheet s = wb.createSheet("Stock Status");
            CellStyle qty = wb.createCellStyle();
            qty.setDataFormat(wb.createDataFormat().getFormat("0.00 \"PC\""));
            CellStyle money = wb.createCellStyle();
            money.setDataFormat(wb.createDataFormat().getFormat("#,##,##0.00"));
            set(s, 0, 0, "SHREE GANESH TRADERS (2026-27)");
            set(s, 1, 0, "Stock Status");
            set(s, 2, 0, "As on 31-03-2026");
            for (int r = 0; r < 3; r++) s.addMergedRegion(new CellRangeAddress(r, r, 0, 6));
            // Row 4 (index 4) and 5: headings; column B is an empty spacer.
            set(s, 4, 0, "Item Name");
            set(s, 4, 2, "Opening");
            set(s, 4, 4, "Closing");
            set(s, 4, 6, "Rate");
            set(s, 5, 2, "Qty");
            set(s, 5, 3, "Value");
            set(s, 5, 4, "Qty");
            set(s, 5, 5, "Value");
            s.addMergedRegion(new CellRangeAddress(4, 5, 0, 0));
            s.addMergedRegion(new CellRangeAddress(4, 4, 2, 3));
            s.addMergedRegion(new CellRangeAddress(4, 4, 4, 5));
            s.addMergedRegion(new CellRangeAddress(4, 5, 6, 6));
            set(s, 6, 0, "PIPES");
            Object[][] items = {
                    {"PLASTO PVC PIPE 110MM", 40, 36800.0, 25, 23000.0, 920.0},
                    {"PLASTO SWR PIPE 75MM", 30, 20670.0, 12, 8268.0, 689.0},
                    {"FINOLEX CPVC PIPE 1 INCH", 120, 46800.0, 80, 31200.0, 390.0},
            };
            int r = 7;
            for (Object[] item : items) {
                set(s, r, 0, (String) item[0]);
                num(s, r, 2, ((Integer) item[1]).doubleValue(), qty);
                num(s, r, 3, (Double) item[2], money);
                num(s, r, 4, ((Integer) item[3]).doubleValue(), qty);
                num(s, r, 5, (Double) item[4], money);
                num(s, r, 6, (Double) item[5], money);
                r++;
            }
            set(s, r, 0, "FITTINGS");
            r++;
            set(s, r, 0, "PLASTO PVC ELBOW 110MM");
            num(s, r, 2, 60, qty);
            num(s, r, 3, 6300, money);
            num(s, r, 4, 45, qty);
            num(s, r, 5, 4725, money);
            num(s, r, 6, 105, money);
            r++;
            set(s, r, 0, "Total");
            Row total = s.getRow(r);
            total.createCell(3).setCellFormula("SUM(D8:D12)");
            total.getCell(3).setCellStyle(money);
            total.createCell(5).setCellFormula("SUM(F8:F12)");
            total.getCell(5).setCellStyle(money);
            wb.getCreationHelper().createFormulaEvaluator().evaluateAll();
            return bytes(wb);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** Sheet 1 empty, the parties on sheet 2, a note on sheet 3. */
    static byte[] multiSheet() {
        try (XSSFWorkbook wb = new XSSFWorkbook()) {
            wb.createSheet("Sheet1");
            Sheet parties = wb.createSheet("Parties");
            String[][] rows = {
                    {"Party Name", "Mobile", "City", "Closing Balance"},
                    {"Sharma Kirana Store", "9876543210", "Indore", "4,500.00 Dr"},
                    {"Gupta Hardware", "9812345678", "Dewas", "12,250.00 Cr"},
                    {"Verma Traders", "9898989898", "Ujjain", "0.00"},
            };
            for (int r = 0; r < rows.length; r++) for (int c = 0; c < rows[r].length; c++) set(parties, r, c, rows[r][c]);
            Sheet notes = wb.createSheet("Notes");
            set(notes, 0, 0, "Exported from Busy 21");
            return bytes(wb);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** An old-format .xls: headings, a merged title, a date, a formula with its saved value. */
    static byte[] oldFormat() {
        try (HSSFWorkbook wb = new HSSFWorkbook()) {
            Sheet s = wb.createSheet("Items");
            set(s, 0, 0, "Price List");
            s.addMergedRegion(new CellRangeAddress(0, 0, 0, 3));
            set(s, 1, 0, "Item");
            set(s, 1, 1, "Unit");
            set(s, 1, 2, "Rate");
            set(s, 1, 3, "Updated");
            CellStyle date = wb.createCellStyle();
            date.setDataFormat(wb.createDataFormat().getFormat("dd-mm-yyyy"));
            String[] names = {"Tata Salt 1kg", "Parle-G 100g", "Fortune Oil 1L"};
            double[] rates = {28, 10, 165};
            for (int i = 0; i < names.length; i++) {
                set(s, 2 + i, 0, names[i]);
                set(s, 2 + i, 1, "PC");
                num(s, 2 + i, 2, rates[i], null);
                Cell d = s.getRow(2 + i).createCell(3);
                d.setCellValue(LocalDate.of(2026, 3, 31));
                d.setCellStyle(date);
            }
            Row sum = s.createRow(5);
            sum.createCell(0).setCellValue("Total");
            sum.createCell(2).setCellFormula("SUM(C3:C5)");
            wb.getCreationHelper().createFormulaEvaluator().evaluateAll();
            return bytes(wb);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /**
     * Numbers stored as text ("00123", "1,250.00"), a mobile and a barcode as numbers, a date as a
     * date and one as a bare serial, a percentage, a formula with its saved value, a formula-like
     * text and Excel's keep-as-text apostrophe.
     */
    static byte[] numbersAndDates() {
        try (XSSFWorkbook wb = new XSSFWorkbook()) {
            Sheet s = wb.createSheet("Items");
            String[] head = {"Code", "Item", "Mobile", "Barcode", "Bill Date", "Serial Date", "GST", "Qty", "Rate", "Amount", "Note"};
            for (int c = 0; c < head.length; c++) set(s, 0, c, head[c]);
            CellStyle date = wb.createCellStyle();
            date.setDataFormat(wb.createDataFormat().getFormat("d-mmm-yy"));
            CellStyle pct = wb.createCellStyle();
            pct.setDataFormat(wb.createDataFormat().getFormat("0%"));
            set(s, 1, 0, "00123");
            set(s, 1, 1, "  Parle-G  ");
            num(s, 1, 2, 9876543210d, null);
            num(s, 1, 3, 8901234567890d, null);
            Cell d = s.getRow(1).createCell(4);
            d.setCellValue(LocalDate.of(2026, 9, 30));
            d.setCellStyle(date);
            num(s, 1, 5, 46295, null); // 30-Sep-2026 as a bare serial: no date format, left as the number
            num(s, 1, 6, 0.18, pct);
            set(s, 1, 7, "1,250.00");
            num(s, 1, 8, 10.5, null);
            s.getRow(1).createCell(9).setCellFormula("VALUE(SUBSTITUTE(H2,\",\",\"\"))*I2");
            set(s, 1, 10, "=HYPERLINK(\"http://example.invalid\",\"click\")");
            set(s, 2, 0, "'00456");
            set(s, 2, 1, "'=SUM(A1:A2)");
            wb.getCreationHelper().createFormulaEvaluator().evaluateAll();
            return bytes(wb);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** A workbook with a sheet and no rows. */
    static byte[] noRows() {
        try (XSSFWorkbook wb = new XSSFWorkbook()) {
            wb.createSheet("Sheet1");
            return bytes(wb);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** {@link #multiSheet} saved with a password to open (agile encryption, as Excel does). */
    static byte[] passwordProtected() {
        try (POIFSFileSystem fs = new POIFSFileSystem()) {
            EncryptionInfo info = new EncryptionInfo(EncryptionMode.agile);
            Encryptor encryptor = info.getEncryptor();
            encryptor.confirmPassword("munim123");
            try (OutputStream os = encryptor.getDataStream(fs)) {
                os.write(multiSheet());
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            fs.writeFilesystem(out);
            return out.toByteArray();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    // ------------------------------------------------------------------ text files

    /** Excel's "Unicode Text": UTF-16 LE with its mark, tab separated. */
    static byte[] utf16Tsv() {
        String text = "Name\tMobile\tCity\tBalance\r\n"
                + "राम किराना स्टोर\t9876543210\tइंदौर\t4500\r\n"
                + "Gupta Hardware\t9812345678\tDewas\t12250.50\r\n";
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(0xFF);
        out.write(0xFE);
        out.writeBytes(text.getBytes(StandardCharsets.UTF_16LE));
        return out.toByteArray();
    }

    /** Excel on a European-set Windows: Windows-1252, semicolons, comma decimals. */
    static byte[] windows1252() {
        String text = "Name;City;Balance\r\nCafé Rao;Pune;1.250,00\r\nMüller Exports;Surat;€ 300,00\r\n";
        return text.getBytes(Charset.forName("windows-1252"));
    }

    /** UTF-8 with a byte-order mark and Hindi headings. */
    static byte[] hindiBom() {
        String text = "﻿नाम,मोबाइल,शहर,बकाया\n"
                + "शर्मा जनरल स्टोर,9876543210,भोपाल,\"1,500\"\n"
                + "Verma Traders,9898989898,Indore,250\n";
        return text.getBytes(StandardCharsets.UTF_8);
    }

    /** Quoted cells holding the separator, doubled quotes and line breaks; Excel's apostrophe; a formula as text. */
    static byte[] quotedMultiline() {
        String text = "Name,Address,Mobile,Note\r\n"
                + "\"Sharma Traders\",\"Shop 12,\r\nMain Road\",'9876543210,\"Says \"\"call first\"\"\"\r\n"
                + "Gupta Stores,\"Plot 4\nNear Bus Stand\",9812345678,\"=HYPERLINK(\"\"http://example.invalid\"\",\"\"x\"\")\"\r\n"
                + "\r\n"
                + "Verma & Sons,Sadar Bazar,9898989898,\r\n";
        return text.getBytes(StandardCharsets.UTF_8);
    }

    static byte[] pipeSeparated() {
        return ("Item|Qty|Rate\nTata Salt|20|28.00\nParle-G|60|10.00\nSurf Excel 1kg|12|135.00\n").getBytes(StandardCharsets.UTF_8);
    }

    /** A report printed to a text file: columns lined up with spaces. */
    static byte[] fixedWidth() {
        return ("STOCK SUMMARY\n"
                + "Item Name                 Qty      Rate      Value\n"
                + "Tata Salt 1kg              20     28.00     560.00\n"
                + "Parle-G 100g               60     10.00     600.00\n"
                + "Fortune Oil 1L             12    165.00   1980.00\n").getBytes(StandardCharsets.US_ASCII);
    }

    /** An "Excel" export that is really a web page: a merged title, entities, a rowspan. */
    static byte[] webPage() {
        String html = "<html><head><style>td{color:red}</style><script>var x='<td>no</td>';</script></head><body>"
                + "<table border=1><tr><td colspan=\"3\"><b>Party Ledger</b></td></tr>"
                + "<tr><th>Party</th><th>City</th><th>Balance</th></tr>"
                + "<tr><td>Sharma &amp; Sons</td><td rowspan=2>Indore</td><td>1,200.00&nbsp;Dr</td></tr>"
                + "<tr><td>Gupta&#39;s Store</td><td>&#8377; 300.00 Cr</td></tr>"
                + "</table></body></html>";
        return html.getBytes(StandardCharsets.UTF_8);
    }

    // ------------------------------------------------------------------ PDFs

    private static final PDType1Font REGULAR = new PDType1Font(Standard14Fonts.FontName.HELVETICA);
    private static final PDType1Font BOLD = new PDType1Font(Standard14Fonts.FontName.HELVETICA_BOLD);
    private static final PDType1Font ITALIC = new PDType1Font(Standard14Fonts.FontName.HELVETICA_BOLD_OBLIQUE);

    private static void left(PDPageContentStream cs, PDType1Font font, float size, float x, float y, String text) throws IOException {
        cs.beginText();
        cs.setFont(font, size);
        cs.newLineAtOffset(x, y);
        cs.showText(text);
        cs.endText();
    }

    private static void right(PDPageContentStream cs, PDType1Font font, float size, float x, float y, String text) throws IOException {
        left(cs, font, size, x - font.getStringWidth(text) / 1000 * size, y, text);
    }

    /** Sl, name, quantity, rate, discount %, amount: the 13 rows of TallyInvoicePdfImportTest's invoice. */
    static final String[][] DDS_ITEMS = {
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

    /**
     * The Tally invoice of TallyInvoicePdfImportTest (DDS/2289/2026-27), drawn the same way: each item
     * row's cells after the name drawn right to left, as Tally writes them.
     */
    static byte[] tallyInvoice() {
        final float SL = 40, NAME = 50, QTY_RIGHT = 372, RATE_RIGHT = 418, PER = 421, DISC_RIGHT = 470, AMOUNT_RIGHT = 540;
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
                for (String[] item : DDS_ITEMS) {
                    right(cs, REGULAR, item[0].length() > 1 ? 5 : 8, NAME - 2, y, item[0]);
                    left(cs, BOLD, 8.5f, NAME, y, item[1]);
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
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** Sl, name (a second line when it wraps), HSN, quantity, rate, amount. */
    static final String[][] PRIME_ITEMS = {
            {"1", "ASHIRVAD CPVC PIPE SDR-11 1 INCH", "(3 MTR LENGTH)", "39172390", "40 NOS", "412.00", "16,480.00"},
            {"2", "ASHIRVAD CPVC ELBOW 1 INCH", "", "39174000", "150 NOS", "21.50", "3,225.00"},
            {"3", "ASHIRVAD SOLVENT CEMENT 237 ML", "TIN WITH BRUSH APPLICATOR", "35069190", "24 NOS", "185.00", "4,440.00"},
            {"4", "ASHIRVAD CPVC TEE 1 INCH", "", "39174000", "100 NOS", "27.80", "2,780.00"},
    };

    /**
     * A TallyPrime "Tax Invoice" print: seller and buyer blocks, an HSN/SAC column, long names that
     * wrap onto a second line, then CGST, SGST and a Total. Drawn left to right, as a print to PDF does.
     */
    static byte[] tallyPrimeInvoice() {
        final float SL = 42, NAME = 62, HSN = 262, QTY_RIGHT = 372, RATE_RIGHT = 430, PER = 442, AMOUNT_RIGHT = 548;
        try (PDDocument doc = new PDDocument(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            PDPage page = new PDPage(PDRectangle.A4);
            doc.addPage(page);
            try (PDPageContentStream cs = new PDPageContentStream(doc, page)) {
                left(cs, BOLD, 11, 265, 805, "Tax Invoice");
                left(cs, BOLD, 10, SL, 785, "MAHAVIR SANITARY STORES");
                left(cs, REGULAR, 8, SL, 774, "12, Siyaganj Main Road, Indore");
                left(cs, REGULAR, 8, SL, 763, "GSTIN/UIN: 23ABCDE1234F1Z5");
                left(cs, REGULAR, 8, 330, 785, "Invoice No.");
                left(cs, REGULAR, 8, 450, 785, "Dated");
                left(cs, BOLD, 8, 330, 774, "MSS/102/26-27");
                left(cs, BOLD, 8, 450, 774, "2-Oct-26");
                left(cs, REGULAR, 8, SL, 745, "Buyer (Bill to)");
                left(cs, BOLD, 9, SL, 734, "GUPTA HARDWARE");
                left(cs, REGULAR, 8, SL, 723, "Station Road, Dewas");
                float y = 700;
                left(cs, BOLD, 8, SL, y, "Sl No.");
                left(cs, BOLD, 8, NAME + 40, y, "Description of Goods");
                left(cs, BOLD, 8, HSN, y, "HSN/SAC");
                left(cs, BOLD, 8, 330, y, "Quantity");
                left(cs, BOLD, 8, 405, y, "Rate");
                left(cs, BOLD, 8, PER, y, "per");
                left(cs, BOLD, 8, 515, y, "Amount");
                y = 680;
                for (String[] item : PRIME_ITEMS) {
                    left(cs, REGULAR, 8, SL, y, item[0]);
                    left(cs, BOLD, 8, NAME, y, item[1]);
                    left(cs, REGULAR, 8, HSN, y, item[3]);
                    right(cs, BOLD, 8, QTY_RIGHT, y, item[4]);
                    right(cs, REGULAR, 8, RATE_RIGHT, y, item[5]);
                    left(cs, REGULAR, 8, PER, y, "NOS");
                    right(cs, BOLD, 8, AMOUNT_RIGHT, y, item[6]);
                    if (!item[2].isEmpty()) left(cs, ITALIC, 7, NAME, y - 9, item[2]);
                    y -= 24;
                }
                right(cs, REGULAR, 8, AMOUNT_RIGHT, y, "26,925.00");
                y -= 14;
                right(cs, ITALIC, 8, 330, y, "Output CGST @ 9%");
                right(cs, BOLD, 8, AMOUNT_RIGHT, y, "2,423.25");
                y -= 14;
                right(cs, ITALIC, 8, 330, y, "Output SGST @ 9%");
                right(cs, BOLD, 8, AMOUNT_RIGHT, y, "2,423.25");
                y -= 14;
                right(cs, ITALIC, 8, 330, y, "Round Off");
                right(cs, BOLD, 8, AMOUNT_RIGHT, y, "0.50");
                y -= 20;
                right(cs, REGULAR, 8, 330, y, "Total");
                right(cs, BOLD, 8, QTY_RIGHT, y, "314 NOS");
                right(cs, BOLD, 9, AMOUNT_RIGHT, y, "Rs. 31,772.00");
            }
            doc.save(out);
            return out.toByteArray();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /**
     * A list PDF: a title, a heading row and rows, each cell at its column's x (a cell right-aligned
     * there when {@code rightAligned[c]}); a null cell is left blank; a row of one string is drawn
     * as one string at the first column (its words a space apart, as some exports write a line).
     */
    static byte[] listPdf(String title, float[] xs, boolean[] rightAligned, String[]... rows) {
        try (PDDocument doc = new PDDocument(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            PDPage page = new PDPage(PDRectangle.A4);
            doc.addPage(page);
            try (PDPageContentStream cs = new PDPageContentStream(doc, page)) {
                left(cs, BOLD, 12, 40, 800, title);
                float y = 770;
                for (String[] row : rows) {
                    for (int c = 0; c < row.length; c++) {
                        if (row[c] == null) continue;
                        if (row.length > 1 && rightAligned[c]) right(cs, REGULAR, 9, xs[c], y, row[c]);
                        else left(cs, REGULAR, 9, xs[c], y, row[c]);
                    }
                    y -= 16;
                }
            }
            doc.save(out);
            return out.toByteArray();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** Dues: a blank Mobile on row 2, a blank Bill No. on row 3, and row 4 drawn as one string. */
    static byte[] duesBlankMobile() {
        float[] xs = {40, 80, 250, 340, 520};
        boolean[] right = {false, false, false, false, true};
        return listPdf("Dues List (Baki)", xs, right,
                new String[]{"S.No", "Customer Name", "Mobile", "Bill No.", "Amount"},
                new String[]{"1", "Ganesh Kirana Traders", "9876500000", "B-101", "1,500.00"},
                new String[]{"2", "Sharma General Store", null, "B-102", "2,250.50"},
                new String[]{"3", "Verma & Sons", "9812300000", null, "600.00"},
                new String[]{"4 Gupta Hardware Traders 9898900000"},
                new String[]{"5", "Jain Provision", null, null, "75.00"});
    }

    /** Customers: blank City and Mobile cells, balances with Dr/Cr. */
    static byte[] customersBlankCity() {
        float[] xs = {40, 70, 240, 330, 540};
        boolean[] right = {false, false, false, false, true};
        return listPdf("Customer List", xs, right,
                new String[]{"Sl", "Party Name", "Mobile", "City", "Balance"},
                new String[]{"1", "Agarwal Stores", "9826011111", "Indore", "4,500.00 Dr"},
                new String[]{"2", "Bansal Traders", "9826022222", null, "1,200.00 Cr"},
                new String[]{"3", "Chouhan Kirana", null, "Dewas", "300.00 Dr"},
                new String[]{"4", "Dubey Medical", null, null, "0.00"});
    }

    /** The bill as a photo would show it: black text on white, 1240 × 1754 (A4 at 150 DPI). */
    static BufferedImage billImage(int type) {
        BufferedImage image = new BufferedImage(1240, 1754, type);
        Graphics2D g = image.createGraphics();
        g.setColor(Color.WHITE);
        g.fillRect(0, 0, image.getWidth(), image.getHeight());
        g.setColor(Color.BLACK);
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_OFF);
        g.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 40));
        g.drawString("BALAJI PROVISION STORE", 300, 120);
        g.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 28));
        g.drawString("Bill No. 4417     Date 02-10-2026", 100, 200);
        g.drawString("Item                      Qty      Rate     Amount", 100, 280);
        String[] lines = {"Tata Salt 1kg              20      28.00     560.00",
                "Parle-G 100g               60      10.00     600.00",
                "Fortune Oil 1L             12     165.00    1980.00"};
        int y = 340;
        for (String line : lines) {
            g.drawString(line, 100, y);
            y += 50;
        }
        g.drawString("Total                                          3140.00", 100, y + 30);
        g.dispose();
        return image;
    }

    /** The bill photo as a JPEG. */
    static byte[] billPhoto() {
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            ImageIO.write(billImage(BufferedImage.TYPE_INT_RGB), "jpg", out);
            return out.toByteArray();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /**
     * A scanned invoice: page 1 a phone scan (a JPEG filling the page), page 2 an office scanner's
     * black-and-white fax picture (CCITT G4). No text layer at all.
     */
    static byte[] scannedInvoice() {
        try (PDDocument doc = new PDDocument(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            PDPage one = new PDPage(PDRectangle.A4);
            doc.addPage(one);
            PDImageXObject jpeg = JPEGFactory.createFromImage(doc, billImage(BufferedImage.TYPE_INT_RGB), 0.8f);
            try (PDPageContentStream cs = new PDPageContentStream(doc, one)) {
                cs.drawImage(jpeg, 0, 0, PDRectangle.A4.getWidth(), PDRectangle.A4.getHeight());
            }
            PDPage two = new PDPage(PDRectangle.A4);
            doc.addPage(two);
            PDImageXObject fax = CCITTFactory.createFromImage(doc, billImage(BufferedImage.TYPE_BYTE_BINARY));
            try (PDPageContentStream cs = new PDPageContentStream(doc, two)) {
                cs.drawImage(fax, 0, 0, PDRectangle.A4.getWidth(), PDRectangle.A4.getHeight());
            }
            doc.save(out);
            return out.toByteArray();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** Kruti Dev text: Hindi written with Latin letters standing for Devanagari shapes. */
    static final String[] KRUTI_LINES = {
            "Jh x.ks'k fdjkuk LVksj",
            "eky dh lwph",
            "Ø-la-\tlkeku dk uke\tek=k\tnj\tjde",
            "1\tikjys th fcLdqV\t60 iSdsV\t105-00\t6300-00",
            "2\tVkVk ued\t20 fdyks\t28-00\t560-00",
            "3\tfQapj phuh\t50 fdyks\t42-00\t2100-00",
            "4\tljlksa dk rsy\t15 yhVj\t165-00\t2475-00",
            "5\tewax nky\t25 fdyks\t98-00\t2450-00",
            "dqy jde\t13885-00",
    };

    /** A price list typed in Kruti Dev: the font's name says so, and the text is Latin junk. */
    static byte[] krutiDevPriceList() {
        float[] xs = {40, 80, 260, 340, 420};
        try (PDDocument doc = new PDDocument(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            PDPage page = new PDPage(PDRectangle.A4);
            doc.addPage(page);
            PDType1Font kruti = new PDType1Font(Standard14Fonts.FontName.HELVETICA);
            try (PDPageContentStream cs = new PDPageContentStream(doc, page)) {
                float y = 780;
                for (String line : KRUTI_LINES) {
                    String[] cells = line.split("\t");
                    for (int i = 0; i < cells.length; i++) left(cs, kruti, 11, xs[i], y, cells[i]);
                    y -= 22;
                }
            }
            // The font as a Kruti Dev PDF names it (the shapes would be its own; here Helvetica's).
            kruti.getCOSObject().setName(COSName.BASE_FONT, "KrutiDev010");
            doc.save(out);
            return out.toByteArray();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    // ------------------------------------------------------------------ zips

    /** A zip of the Tally invoice and the bill photo, plus {@code extra} entries. */
    static byte[] zip(Map<String, byte[]> extra) {
        Map<String, byte[]> entries = new LinkedHashMap<>();
        entries.put("bill-photo.jpg", billPhoto());
        entries.put("__MACOSX/._DDS-2289.pdf", new byte[]{1, 2, 3});
        entries.put("Invoices/DDS-2289.pdf", tallyInvoice());
        entries.putAll(extra);
        return zipOf(entries);
    }

    static byte[] zipOf(Map<String, byte[]> entries) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (ZipOutputStream z = new ZipOutputStream(out)) {
            for (Map.Entry<String, byte[]> e : entries.entrySet()) {
                z.putNextEntry(new ZipEntry(e.getKey()));
                z.write(e.getValue());
                z.closeEntry();
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return out.toByteArray();
    }

    // ------------------------------------------------------------------ helpers

    private static void set(Sheet s, int r, int c, String text) {
        Row row = s.getRow(r) == null ? s.createRow(r) : s.getRow(r);
        row.createCell(c).setCellValue(text);
    }

    private static void num(Sheet s, int r, int c, double value, CellStyle style) {
        Row row = s.getRow(r) == null ? s.createRow(r) : s.getRow(r);
        Cell cell = row.createCell(c);
        cell.setCellValue(value);
        if (style != null) cell.setCellStyle(style);
    }

    private static byte[] bytes(Workbook wb) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        wb.write(out);
        return out.toByteArray();
    }

    /** A fixture as written to the test resources. */
    static byte[] read(String name) {
        try (InputStream in = UniversalFixtures.class.getResourceAsStream("/imports/universal/" + name)) {
            if (in == null) throw new IllegalStateException("No fixture " + name + ": run UniversalFixturesWriter");
            return in.readAllBytes();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** Writes every fixture into {@code dir}. */
    static void writeAll(Path dir) throws IOException {
        Files.createDirectories(dir);
        for (Map.Entry<String, byte[]> e : all().entrySet()) Files.write(dir.resolve(e.getKey()), e.getValue());
    }
}
