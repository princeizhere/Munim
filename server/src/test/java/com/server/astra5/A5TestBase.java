package com.server.astra5;

import com.server.astra4.A4TestBase;

import java.io.ByteArrayOutputStream;
import java.lang.management.ManagementFactory;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.zip.Deflater;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * Shared fixture for the checks of the 27 Oct "Astra round 5" review (A5-n): A4TestBase's people
 * and firms (owner O owns firms A and B; cashier S works in A), plus hand-made .xlsx files and a
 * way to read them with the server's own reader. Runs against the local munim_test database only
 * (application-test.properties), never Supabase.
 * <p>
 * Each test asserts the CORRECT, secure behaviour: a failing test means the finding is true.
 */
public abstract class A5TestBase extends A4TestBase {

    protected static final long MIB = 1024L * 1024;

    protected static void log(String finding, String line) {
        System.out.println("[ASTRA5 " + finding + "] " + line);
    }

    // ------------------------------------------------------------------ hand-made .xlsx

    private static final String MAIN = "http://schemas.openxmlformats.org/spreadsheetml/2006/main";
    private static final String REL = "http://schemas.openxmlformats.org/officeDocument/2006/relationships";

    /**
     * The parts of a one-sheet .xlsx, as Excel lays them out (no styles): the sheet's rows and
     * the shared strings are given as XML, so they can say anything a hostile file could.
     */
    protected static Map<String, byte[]> xlsxParts(String sheetData, List<String> sharedStrings) {
        Map<String, byte[]> parts = new LinkedHashMap<>();
        parts.put("[Content_Types].xml", utf8("<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>"
                + "<Types xmlns=\"http://schemas.openxmlformats.org/package/2006/content-types\">"
                + "<Default Extension=\"rels\" ContentType=\"application/vnd.openxmlformats-package.relationships+xml\"/>"
                + "<Default Extension=\"xml\" ContentType=\"application/xml\"/>"
                + "<Override PartName=\"/xl/workbook.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml\"/>"
                + "<Override PartName=\"/xl/worksheets/sheet1.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml\"/>"
                + "<Override PartName=\"/xl/sharedStrings.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.spreadsheetml.sharedStrings+xml\"/>"
                + "</Types>"));
        parts.put("_rels/.rels", utf8("<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>"
                + "<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\">"
                + "<Relationship Id=\"rId1\" Type=\"" + REL + "/officeDocument\" Target=\"xl/workbook.xml\"/>"
                + "</Relationships>"));
        parts.put("xl/workbook.xml", utf8("<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>"
                + "<workbook xmlns=\"" + MAIN + "\" xmlns:r=\"" + REL + "\">"
                + "<sheets><sheet name=\"Customers\" sheetId=\"1\" r:id=\"rId1\"/></sheets></workbook>"));
        parts.put("xl/_rels/workbook.xml.rels", utf8("<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>"
                + "<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\">"
                + "<Relationship Id=\"rId1\" Type=\"" + REL + "/worksheet\" Target=\"worksheets/sheet1.xml\"/>"
                + "<Relationship Id=\"rId2\" Type=\"" + REL + "/sharedStrings\" Target=\"sharedStrings.xml\"/>"
                + "</Relationships>"));
        parts.put("xl/worksheets/sheet1.xml", utf8("<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>"
                + "<worksheet xmlns=\"" + MAIN + "\"><sheetData>" + sheetData + "</sheetData></worksheet>"));
        StringBuilder sst = new StringBuilder("<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?><sst xmlns=\"")
                .append(MAIN).append("\" count=\"").append(sharedStrings.size()).append("\" uniqueCount=\"")
                .append(sharedStrings.size()).append("\">");
        for (String s : sharedStrings) sst.append("<si><t>").append(s).append("</t></si>");
        parts.put("xl/sharedStrings.xml", utf8(sst.append("</sst>").toString()));
        return parts;
    }

    /** A customers list as the import reads it: a "Name" / "Mobile" heading and one customer. */
    protected static Map<String, byte[]> customerParts(String name) {
        return xlsxParts("<row r=\"1\"><c r=\"A1\" t=\"s\"><v>0</v></c><c r=\"B1\" t=\"s\"><v>1</v></c></row>"
                        + "<row r=\"2\"><c r=\"A2\" t=\"s\"><v>2</v></c><c r=\"B2\" t=\"s\"><v>3</v></c></row>",
                List.of("Name", "Mobile", name, "9876543210"));
    }

    /** Zips the parts (deflated, at the strongest level). */
    protected static byte[] zip(Map<String, byte[]> parts) throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(bytes)) {
            zip.setLevel(Deflater.BEST_COMPRESSION);
            for (Map.Entry<String, byte[]> p : parts.entrySet()) {
                zip.putNextEntry(new ZipEntry(p.getKey()));
                zip.write(p.getValue());
                zip.closeEntry();
            }
        }
        return bytes.toByteArray();
    }

    /**
     * {@code size} bytes that deflate about 50 to 60 times: zeros with a random byte every 192. POI
     * refuses a part that expands more than 100 times, so these pass its zip-bomb guard.
     */
    protected static byte[] junk(int size) {
        byte[] b = new byte[size];
        Random r = new Random(size);
        for (int i = 0; i < size; i += 192) b[i] = (byte) (1 + r.nextInt(255));
        return b;
    }

    protected static byte[] utf8(String s) {
        return s.getBytes(StandardCharsets.UTF_8);
    }

    // ------------------------------------------------------------------ the server's reader

    /** What SpreadsheetRows.excel read (its Sheet record, package-private there). */
    protected record Read(List<List<String>> rows, List<?> problems) {}

    /** SpreadsheetRows.excel(bytes): the reader every Excel import goes through. */
    @SuppressWarnings("unchecked")
    protected static Read excel(byte[] bytes) throws Exception {
        Class<?> rowsClass = Class.forName("com.server.service.SpreadsheetRows");
        Method excel = rowsClass.getDeclaredMethod("excel", byte[].class);
        excel.setAccessible(true);
        Object sheet = excel.invoke(null, (Object) bytes);
        Method rows = sheet.getClass().getDeclaredMethod("rows");
        Method problems = sheet.getClass().getDeclaredMethod("problems");
        rows.setAccessible(true);
        problems.setAccessible(true);
        return new Read((List<List<String>>) rows.invoke(sheet), (List<?>) problems.invoke(sheet));
    }

    /** Heap in use after a few full collections (what is still held). */
    protected static long usedAfterGc() throws InterruptedException {
        for (int i = 0; i < 4; i++) {
            System.gc();
            Thread.sleep(50);
        }
        return ManagementFactory.getMemoryMXBean().getHeapMemoryUsage().getUsed();
    }

    /** Bytes this thread has allocated so far (exact, unlike the heap in use). */
    protected static long allocated() {
        return ((com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean()).getCurrentThreadAllocatedBytes();
    }
}
