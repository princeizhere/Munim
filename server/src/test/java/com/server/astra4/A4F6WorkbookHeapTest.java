package com.server.astra4;

import org.apache.commons.compress.archivers.zip.ZipArchiveInputStream;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.xssf.streaming.SXSSFSheet;
import org.apache.poi.xssf.streaming.SXSSFWorkbook;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.lang.management.ManagementFactory;
import java.lang.reflect.Method;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * A4-6 (confirmed 27 Oct 2026): SpreadsheetRows.excel loaded the whole workbook with
 * {@code WorkbookFactory.create} before its 50,000-row / 60-column limits applied, so the heap an
 * .xlsx needed grew with everything in it: 100k cells held ~67 MB, about 162x the upload. It now
 * streams the sheet (XSSFReader), keeping only the rows it reads.
 * <p>
 * Quick, safe check: two small plain .xlsx files (100k and 200k numeric cells, well under 1 MB),
 * read by SpreadsheetRows.excel itself. The heap it keeps (its rows) per uploaded byte is measured
 * and projected to the 10 MB upload limit.
 * <p>
 * Correct behaviour: a 10 MB upload stays within a modest heap budget (here: 256 MB, under the
 * ~358 MB heap the Dockerfile gives the server: 512 MB x MaxRAMPercentage=70).
 */
class A4F6WorkbookHeapTest {

    private static final long UPLOAD_LIMIT = 10L * 1024 * 1024;

    private static byte[] xlsx(int rows, int cols) throws Exception {
        try (SXSSFWorkbook wb = new SXSSFWorkbook(100)) {
            SXSSFSheet sheet = wb.createSheet("Data");
            for (int r = 0; r < rows; r++) {
                Row row = sheet.createRow(r);
                for (int c = 0; c < cols; c++) row.createCell(c).setCellValue((r * 31L + c * 7L) % 100000);
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            wb.write(out);
            wb.dispose();
            return out.toByteArray();
        }
    }

    private static long uncompressed(byte[] zip) throws Exception {
        long total = 0;
        // commons-compress (as POI reads it): java.util.zip refuses SXSSF's data-descriptor entries.
        try (ZipArchiveInputStream in = new ZipArchiveInputStream(new ByteArrayInputStream(zip), "UTF-8", true, true)) {
            byte[] buf = new byte[8192];
            while (in.getNextEntry() != null) {
                int n;
                while ((n = in.read(buf)) > 0) total += n;
            }
        }
        return total;
    }

    private static long usedAfterGc() throws InterruptedException {
        for (int i = 0; i < 4; i++) {
            System.gc();
            Thread.sleep(50);
        }
        return ManagementFactory.getMemoryMXBean().getHeapMemoryUsage().getUsed();
    }

    private static void log(String line) {
        System.out.println("[ASTRA4 A4-6] " + line);
    }

    @Test
    void a4_6_xlsxHeap_staysBoundedForAMaxSizeUpload() throws Exception {
        // Same POI limits as the server (its static block sets them).
        Class<?> rowsClass = Class.forName("com.server.service.SpreadsheetRows");
        Method excel = rowsClass.getDeclaredMethod("excel", byte[].class);
        excel.setAccessible(true);

        double worstPerByte = 0;
        for (int rows : new int[]{10_000, 20_000}) {
            byte[] file = xlsx(rows, 10);
            long xml = uncompressed(file);

            // The server's own reader: what it keeps once it has read the file (its rows).
            com.sun.management.ThreadMXBean mx = (com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean();
            long before = usedAfterGc();
            long allocated0 = mx.getCurrentThreadAllocatedBytes();
            long t0 = System.nanoTime();
            Object sheet = excel.invoke(null, (Object) file);
            long ms = (System.nanoTime() - t0) / 1_000_000;
            long allocated = mx.getCurrentThreadAllocatedBytes() - allocated0;
            long held = usedAfterGc() - before;
            Method rowsOf = sheet.getClass().getDeclaredMethod("rows");
            Method problemsOf = sheet.getClass().getDeclaredMethod("problems");
            rowsOf.setAccessible(true);
            problemsOf.setAccessible(true);
            List<?> read = (List<?>) rowsOf.invoke(sheet);
            List<?> problems = (List<?>) problemsOf.invoke(sheet);
            // Accepted (no zip-bomb refusal), every row read, each with its 10 cells.
            assertThat(problems).isEmpty();
            assertThat(read).hasSize(rows);
            assertThat((List<?>) read.get(rows - 1)).hasSize(10);

            double perByte = held / (double) file.length;
            worstPerByte = Math.max(worstPerByte, perByte);
            log(String.format("%,d cells: upload %,d B, unzipped %,d B (x%.1f); SpreadsheetRows read %d rows, problems %s;"
                            + " keeps ~%,d B of heap (x%.0f the upload, x%.1f the unzipped XML), allocated %,d B in all, read in %d ms",
                    rows * 10, file.length, xml, xml / (double) file.length, read.size(), problems,
                    held, perByte, held / (double) xml, allocated, ms));
        }
        long projected = (long) (worstPerByte * UPLOAD_LIMIT);
        log(String.format("projected heap for one 10 MB .xlsx of this kind: ~%,d MB (server heap ~358 MB)",
                projected / (1024 * 1024)));

        assertThat(projected).as("heap one 10 MB .xlsx upload needs").isLessThan(256L * 1024 * 1024);
    }
}
