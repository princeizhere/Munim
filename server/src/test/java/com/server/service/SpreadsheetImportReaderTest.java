package com.server.service;

import com.server.dto.importer.ImportParty;
import com.server.dto.importer.ImportPreview;
import com.server.dto.importer.ImportProduct;
import com.server.dto.importer.ImportStock;
import org.apache.poi.hssf.usermodel.HSSFWorkbook;
import org.apache.poi.ss.usermodel.*;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.math.BigDecimal;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Random;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Reading Busy (and Tally) reports saved as Excel or CSV: headings found under title rows,
 * columns matched by the names Busy uses, total rows and repeated headings skipped, Dr/Cr in a
 * cell, a column or a number format, Indian grouping, bill-wise rows added up per account, stock
 * per material centre. A bad file or row never stops the rest.
 */
class SpreadsheetImportReaderTest {

    private static BigDecimal q(String quantity) {
        return new BigDecimal(quantity);
    }

    private final SpreadsheetImportReader reader = new SpreadsheetImportReader();

    /** A workbook from rows; a cell is a String, a Number, or a Number with a format ("1250|#,##0.00 \"Dr\";..."). */
    private static byte[] workbook(boolean xlsx, Object[][] rows) throws Exception {
        try (Workbook book = xlsx ? new XSSFWorkbook() : new HSSFWorkbook()) {
            Sheet sheet = book.createSheet("Report");
            DataFormat fmt = book.createDataFormat();
            for (int r = 0; r < rows.length; r++) {
                Row row = sheet.createRow(r);
                for (int c = 0; c < rows[r].length; c++) {
                    Object v = rows[r][c];
                    if (v == null) continue;
                    Cell cell = row.createCell(c);
                    if (v instanceof Number n) cell.setCellValue(n.doubleValue());
                    else if (v instanceof String s && s.startsWith("=")) cell.setCellFormula(s.substring(1));
                    else if (v instanceof Formatted f) {
                        cell.setCellValue(f.value());
                        CellStyle style = book.createCellStyle();
                        style.setDataFormat(fmt.getFormat(f.format()));
                        cell.setCellStyle(style);
                    } else cell.setCellValue(v.toString());
                }
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            book.write(out);
            return out.toByteArray();
        }
    }

    private record Formatted(double value, String format) {}

    private ImportPreview excel(boolean xlsx, Object[][] rows) throws Exception {
        SpreadsheetRows.Sheet sheet = SpreadsheetRows.excel(workbook(xlsx, rows));
        return reader.read(sheet.rows(), sheet.problems(), "Excel", "report", null);
    }

    private static ImportParty party(List<ImportParty> list, String name) {
        return list.stream().filter(p -> p.name().equals(name)).findFirst().orElseThrow(() -> new AssertionError(name + " not read"));
    }

    private static final String DR_CR = "#,##0.00 \"Dr\";#,##0.00 \"Cr\"";

    @Test
    void aBusyAccountList_inExcel() throws Exception {
        ImportPreview p = excel(true, new Object[][] {
                {"Giriraj Agency"},
                {"Account List as on 25-10-2026"},
                {},
                {"S.No.", "Account Name", "Group", "Mobile No.", "City", "GSTIN/UIN", "Op. Bal. (Rs.)", "Dr/Cr"},
                {1, "Sharma Kirana Store", "Sundry Debtors", "98765 43210", "Indore", "", "1,25,000.00", "Dr"},
                {2, "Verma Traders", "Sundry Debtors", "0731-2345678", "Dewas", "", new Formatted(4500, DR_CR), null},
                {3, "Advance Party", "Sundry Debtors", "", "", "", new Formatted(-2000, DR_CR), null},
                {4, "Mahesh Salt Co", "Sundry Creditors", "9123456789", "Ujjain", "27aaacm1234b1z9", "45,000.00", "Cr"},
                {5, "Cash", "Cash-in-hand", "", "", "", "12,000.00", "Dr"},
                {},
                {"S.No.", "Account Name", "Group", "Mobile No.", "City", "GSTIN/UIN", "Op. Bal. (Rs.)", "Dr/Cr"},
                {6, "Gupta & Sons", "Sundry Debtors (North)", "9826012345", "Indore", "", "800", ""},
                {null, "Grand Total", null, null, null, null, "1,96,300.00", null},
        });
        assertThat(p.customers()).extracting(ImportParty::name)
                .containsExactly("Sharma Kirana Store", "Verma Traders", "Advance Party", "Gupta & Sons");
        ImportParty sharma = party(p.customers(), "Sharma Kirana Store");
        assertThat(sharma.openingDue()).isEqualByComparingTo("125000.00");
        assertThat(sharma.phone()).isEqualTo("9876543210");
        assertThat(sharma.city()).isEqualTo("Indore");
        assertThat(party(p.customers(), "Verma Traders").openingDue()).as("Dr from the cell's format").isEqualByComparingTo("4500");
        assertThat(party(p.customers(), "Verma Traders").phone()).isNull();
        assertThat(party(p.customers(), "Advance Party").openingDue()).as("Cr: an advance").isEqualByComparingTo("0");
        assertThat(party(p.customers(), "Gupta & Sons").openingDue()).as("no side: the usual way round").isEqualByComparingTo("800");
        assertThat(p.suppliers()).singleElement().satisfies(s -> {
            assertThat(s.name()).isEqualTo("Mahesh Salt Co");
            assertThat(s.openingDue()).isEqualByComparingTo("45000.00");
            assertThat(s.gstin()).isEqualTo("27AAACM1234B1Z9");
        });
        assertThat(p.ignored()).as("Cash").isEqualTo(1);
        assertThat(p.problems()).anyMatch(pr -> pr.message().contains("advance of Rs 2,000"));
    }

    @Test
    void aBusyItemList_inOldExcel_withStockPerMaterialCentre() throws Exception {
        ImportPreview p = excel(false, new Object[][] {
                {"Stock Status (Material Centre wise)"},
                {"Item Name", "Item Group", "Unit", "Sale Price", "Purc. Price", "Op. Stock", "Material Centre"},
                {"Aashirvaad Atta 10kg", "Flour", "Bag", 430, 265.5, 100, "Main Store"},
                {"Aashirvaad Atta 10kg", "Flour", "Bag", 430, 265.5, 18, "Godown 2"},
                {"Tata Salt 1kg", "Salt", "Pcs", "28.00", "22.00", "1,000", "Main Store"},
                {"Kashmiri Chilli", "Spices", "kg", "", "", "12.5", "Godown 2"},
                {"Total", null, null, null, null, 1130.5, null},
        });
        assertThat(p.products()).extracting(ImportProduct::name).containsExactly("Aashirvaad Atta 10kg", "Tata Salt 1kg", "Kashmiri Chilli");
        ImportProduct atta = p.products().get(0);
        assertThat(atta.stock()).containsExactly(new ImportStock(null, q("100")), new ImportStock("Godown 2", q("18")));
        assertThat(atta.sellingPrice()).isEqualByComparingTo("430");
        assertThat(atta.costPrice()).isEqualByComparingTo("265.50");
        assertThat(atta.category()).isEqualTo("Flour");
        assertThat(p.products().get(1).stock()).containsExactly(new ImportStock(null, q("1000")));
        // Parts of a unit are kept as they are (27 Oct 2026): 12.5 kg is 12.5, never 13 or 0.
        assertThat(p.products().get(2).stock()).containsExactly(new ImportStock("Godown 2", q("12.5")));
        assertThat(p.products().get(2).sellingPrice()).isNull();
        assertThat(p.warehouses()).containsExactly("Godown 2");
        assertThat(p.problems()).noneMatch(pr -> pr.message().contains("rounded"));
    }

    /**
     * The same unit rules as from Tally (30 Oct 2026): a compound unit ("Box of 12 Nos") becomes the
     * unit the stock is written in, prices are kept in that unit, and nothing is converted.
     */
    @Test
    void aCompoundUnit_isKeptInTheUnitItsStockIsWrittenIn_withNoConversion() throws Exception {
        ImportPreview p = excel(true, new Object[][] {
                {"Item Name", "Unit", "Sale Price", "Purc. Price", "Op. Stock", "Material Centre"},
                {"Bourbon", "Box of 12 Nos", "4.00/Nos", "40.00/Box", "30 Nos", "Main Store"},
                {"Monaco", "Box of 12 Nos", "48.00/Box", "", "10 Box", "Main Store"},
                {"Parle-G Biscuit", "Box of 12 Nos", "600.00", "", "8-6 Box", "Main Store"},
                {"Parle-G Biscuit", "Box of 12 Nos", "600.00", "", "2 Box", "Godown 2"},
                {"Marie Gold", "Box of 12 Nos", "4.50/Nos", "", "10 Box 6 Nos", ""},
                {"Krackjack", "Box of 12 Nos", "", "", "2 Box", "Main Store"},
                {"Krackjack", "Box of 12 Nos", "", "", "6 Nos", "Godown 2"},
                {"Tata Salt 1kg", "Pcs", "28.00", "22.00", "1,000", "Main Store"},
        });
        ImportProduct bourbon = product(p, "Bourbon");
        assertThat(bourbon.unit()).isEqualTo("Nos");
        assertThat(bourbon.stock()).containsExactly(new ImportStock(null, q("30")));
        assertThat(bourbon.sellingPrice()).isEqualByComparingTo("4.00");
        assertThat(bourbon.costPrice()).isNull();
        assertThat(p.problems()).anyMatch(pr -> pr.where().contains("'Bourbon'")
                && pr.message().contains("purchase price 40.00/Box is for one Box, but the item is kept in Nos"));

        ImportProduct monaco = product(p, "Monaco");
        assertThat(monaco.unit()).isEqualTo("Box");
        assertThat(monaco.stock()).containsExactly(new ImportStock(null, q("10")));
        assertThat(monaco.sellingPrice()).isEqualByComparingTo("48.00");

        ImportProduct parle = product(p, "Parle-G Biscuit");
        assertThat(parle.unit()).isEqualTo("Box");
        assertThat(parle.stock()).containsExactly(new ImportStock(null, q("8")), new ImportStock("Godown 2", q("2")));
        assertThat(p.problems()).anyMatch(pr -> pr.where().contains("'Parle-G Biscuit'")
                && pr.message().contains("'8-6 Box' is 8 Box and 6 Nos") && pr.message().contains("the 6 loose Nos are left out"));

        ImportProduct marie = product(p, "Marie Gold");
        assertThat(marie.unit()).isEqualTo("Box");
        assertThat(marie.stock()).containsExactly(new ImportStock(null, q("10")));
        assertThat(marie.sellingPrice()).as("stock in Box, price per Nos").isNull();
        assertThat(p.problems()).anyMatch(pr -> pr.where().contains("'Marie Gold'") && pr.message().contains("sale price 4.50/Nos"));

        ImportProduct krackjack = product(p, "Krackjack");
        assertThat(krackjack.unit()).isEqualTo("Box");
        assertThat(krackjack.stock()).containsExactly(new ImportStock(null, q("2")));
        assertThat(p.problems()).anyMatch(pr -> pr.where().contains("'Krackjack'")
                && pr.message().contains("Opening stock '6 Nos' is in Nos, but the item is kept in Box (its stock '2 Box' is in Box)"));

        // A simple unit is read as before.
        ImportProduct salt = product(p, "Tata Salt 1kg");
        assertThat(salt.unit()).isEqualTo("Pcs");
        assertThat(salt.stock()).containsExactly(new ImportStock(null, q("1000")));
        assertThat(salt.sellingPrice()).isEqualByComparingTo("28.00");
        assertThat(salt.costPrice()).isEqualByComparingTo("22.00");
        assertThat(p.problems()).noneMatch(pr -> pr.where().contains("'Bourbon'") && pr.message().startsWith("Opening stock"));
        assertThat(p.problems()).noneMatch(pr -> pr.where().contains("'Monaco'") || pr.where().contains("'Tata Salt 1kg'"));
    }

    private static ImportProduct product(ImportPreview p, String name) {
        return p.products().stream().filter(x -> x.name().equals(name)).findFirst().orElseThrow(() -> new AssertionError(name + " not read"));
    }

    @Test
    void aGroupedListWithNoGroupColumn_andABillWiseList() throws Exception {
        ImportPreview grouped = excel(true, new Object[][] {
                {"Particulars", "Closing Balance"},
                {"Loose Party", "300.00 Dr"},
                {"Sundry Creditors"},
                {"Mahesh Salt Co", "45,000.00 Cr"},
                {"Patel Oils", "12,000.00 Cr"},
        });
        assertThat(grouped.unsorted()).extracting(ImportParty::name).containsExactly("Loose Party");
        assertThat(grouped.suppliers()).extracting(ImportParty::name).containsExactly("Mahesh Salt Co", "Patel Oils");
        assertThat(grouped.suppliers().get(1).openingDue()).isEqualByComparingTo("12000.00");

        ImportPreview bills = excel(true, new Object[][] {
                {"Account", "Dated", "Type", "Ref. No.", "Ref. Amt.", "Pending Amt.", "Due Date"},
                {"Sharma Kirana Store", "01-03-2026", "Sale", "GIR/112", "5000", "4,000.00", "31-03-2026"},
                {"Sharma Kirana Store", "15-03-2026", "Sale", "GIR/140", "6000", "6,000.00", "14-04-2026"},
                {"Verma Traders", "01-04-2026", "Opening", "OB", "1250.5", "1,250.50", ""},
        });
        assertThat(bills.unsorted()).extracting(ImportParty::name).containsExactly("Sharma Kirana Store", "Verma Traders");
        assertThat(bills.unsorted().get(0).openingDue()).as("added up").isEqualByComparingTo("10000.00");
        assertThat(bills.problems()).anyMatch(pr -> pr.message().contains("added together"));
    }

    @Test
    void accountsWithNoGroup_areThePagesList_withDrCrReadTheirWay() throws Exception {
        byte[] file = workbook(true, new Object[][] {
                {"Account Name", "Op. Bal.", "Dr/Cr"},
                {"Bharat Oil Mills", "40,000.00", "Cr"},
                {"Kumar Stores", "2,500.00", "Dr"},
        });
        SpreadsheetRows.Sheet sheet = SpreadsheetRows.excel(file);
        ImportPreview asSuppliers = reader.read(sheet.rows(), sheet.problems(), "Excel", "report", ImportService.Section.SUPPLIERS);
        assertThat(asSuppliers.unsorted()).isEmpty();
        assertThat(party(asSuppliers.suppliers(), "Bharat Oil Mills").openingDue()).as("Cr: owed to them").isEqualByComparingTo("40000");
        assertThat(party(asSuppliers.suppliers(), "Kumar Stores").openingDue()).as("Dr: an advance to them").isEqualByComparingTo("0");

        ImportPreview asCustomers = reader.read(sheet.rows(), sheet.problems(), "Excel", "report", ImportService.Section.CUSTOMERS);
        assertThat(party(asCustomers.customers(), "Kumar Stores").openingDue()).as("Dr: they owe").isEqualByComparingTo("2500");
        assertThat(party(asCustomers.customers(), "Bharat Oil Mills").openingDue()).as("Cr: an advance").isEqualByComparingTo("0");
    }

    @Test
    void aCsv_inTheWindowsCodePage_withSemicolonsAndQuotes() {
        String csv = "Item List\r\n\r\n\"Item Name\";\"Group\";\"Unit\";\"Sale Price\";\"Op. Qty\"\r\n"
                + "\"Café Coffee 200g\";\"Beverages\";\"Pkt\";\"1,250.00\";\"40\"\r\n"
                + "\"Sugar, Loose\";\"Grocery\";\"kg\";\"45\";\"-5\"\r\n";
        SpreadsheetRows.Sheet sheet = SpreadsheetRows.csv(csv.getBytes(Charset.forName("windows-1252")));
        ImportPreview p = reader.read(sheet.rows(), sheet.problems(), "CSV", "items.csv", null);
        assertThat(p.products()).extracting(ImportProduct::name).containsExactly("Café Coffee 200g", "Sugar, Loose");
        assertThat(p.products().get(0).sellingPrice()).isEqualByComparingTo("1250.00");
        assertThat(p.products().get(1).stock()).isEmpty();
        assertThat(p.problems()).anyMatch(pr -> pr.message().contains("negative"));

        SpreadsheetRows.Sheet utf8 = SpreadsheetRows.csv(("﻿" + csv.replace(';', ',')).getBytes(StandardCharsets.UTF_8));
        assertThat(reader.read(utf8.rows(), utf8.problems(), "CSV", "items.csv", null).products()).hasSize(2);
    }

    @Test
    void noHeadings_orNotAWorkbook_saySo_andNeverThrow() throws Exception {
        ImportPreview none = excel(true, new Object[][] {{"hello", "world"}, {"1", "2"}});
        assertThat(none.problems()).singleElement().satisfies(pr -> assertThat(pr.message()).contains("No column headings"));

        byte[] noise = new byte[50_000];
        new Random(3).nextBytes(noise);
        noise[0] = 'P'; noise[1] = 'K'; noise[2] = 3; noise[3] = 4; // looks like a zip, isn't
        SpreadsheetRows.Sheet broken = SpreadsheetRows.excel(noise);
        assertThat(broken.problems()).singleElement().satisfies(pr -> assertThat(pr.message()).contains("couldn't be opened"));
        assertThat(reader.read(broken.rows(), broken.problems(), "Excel", "x.xlsx", null).products()).isEmpty();
    }
}
