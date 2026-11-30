package com.server.astra5;

import com.server.model.FirmRole;
import com.server.model.User;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MvcResult;

import java.lang.management.ManagementFactory;
import java.lang.management.MemoryPoolMXBean;
import java.lang.management.MemoryType;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * A5-1 (high): SpreadsheetRows opened an .xlsx with {@code OPCPackage.open(InputStream)}, which
 * unpacks every part of the zip into a byte array and keeps them all until the package is closed,
 * before the sheet is streamed. POI's limits (1,000 parts, 16 MB each, at most 100 times the
 * packed size) still let a 10 MB upload hold about 1 GB, and nothing counts the parts together.
 * An .xlsx inside an uploaded .zip counts towards the zip's 120 MiB cap only at its packed size.
 * <p>
 * Safe here: parts the sheet never uses ({@code xl/media/junkN.png}, zeros with a random byte
 * every 192, which deflate ~55x), 8 to 32 MiB of them for the growth check and 120 MiB for the
 * refusal check; at most ~300 MB of heap with the old reader, under -Xmx2g.
 * <p>
 * Correct behaviour: the parts the sheet doesn't need are never held in memory (the heap a read
 * takes doesn't grow with them), and a package whose parts unpack past a total budget is refused,
 * uploaded on its own or inside a .zip.
 * <p>
 * Found on the second look, after the file-backed fix (27 Oct): (a) a sheet the workbook lists
 * many times was read once per listing, outside the budget (a 1 MiB sheet listed 100 times took
 * 278 ms, growing with listings x sheet size); (b) the parts POI reads whole into an object model
 * as it opens the package (relationships, content types, styles) take 8 to 12 times their size in
 * heap (an 8 MiB workbook.xml.rels: +98 MB), and each could be 16 MiB. Correct: the sheet XML read
 * counts towards the budget and at most 100 sheets are looked at; those parts are capped together.
 */
class A5F1XlsxUnpackedBudgetTest extends A5TestBase {

    /** A customers .xlsx plus {@code parts} unused pictures of {@code partBytes} each (never parsed, only unpacked). */
    private static byte[] padded(String customer, int parts, int partBytes) throws Exception {
        Map<String, byte[]> all = new LinkedHashMap<>(customerParts(customer));
        String types = new String(all.get("[Content_Types].xml"), java.nio.charset.StandardCharsets.UTF_8);
        all.put("[Content_Types].xml", utf8(types.replace("</Types>", "<Default Extension=\"png\" ContentType=\"image/png\"/></Types>")));
        byte[] junk = junk(partBytes);
        for (int i = 1; i <= parts; i++) all.put("xl/media/junk" + i + ".png", junk);
        return zip(all);
    }

    private static long oldGenPeakReset() {
        long base = 0;
        for (MemoryPoolMXBean pool : ManagementFactory.getMemoryPoolMXBeans()) {
            if (pool.getType() == MemoryType.HEAP && pool.getName().contains("Old")) {
                pool.resetPeakUsage();
                base += pool.getPeakUsage().getUsed();
            }
        }
        return base;
    }

    private static long oldGenPeak() {
        long peak = 0;
        for (MemoryPoolMXBean pool : ManagementFactory.getMemoryPoolMXBeans()) {
            if (pool.getType() == MemoryType.HEAP && pool.getName().contains("Old")) peak += pool.getPeakUsage().getUsed();
        }
        return peak;
    }

    @Test
    void a5_1_unusedParts_areNotHeldInMemory() throws Exception {
        excel(padded("Warm " + run, 1, (int) MIB)); // warm up POI

        long[] unpacked = new long[3];
        long[] alloc = new long[3];
        int i = 0;
        for (int parts : new int[]{4, 8, 16}) {
            byte[] file = padded("Growth " + run, parts, (int) (2 * MIB));
            usedAfterGc();
            long peak0 = oldGenPeakReset();
            long a0 = allocated();
            long t0 = System.nanoTime();
            Read read = excel(file);
            long ms = (System.nanoTime() - t0) / 1_000_000;
            alloc[i] = allocated() - a0;
            long peak = oldGenPeak() - peak0;
            unpacked[i] = parts * 2 * MIB;
            log("A5-1", String.format("upload %,d B with %d unused parts (%,d B unpacked, x%.0f): read %d rows, problems %s;"
                            + " allocated %,d B (%.2f B per unpacked byte), old-gen peak +%,d B, %d ms",
                    file.length, parts, unpacked[i], unpacked[i] / (double) file.length, read.rows().size(), read.problems(),
                    alloc[i], alloc[i] / (double) unpacked[i], peak, ms));
            assertThat(read.rows()).as("the sheet is still read").hasSize(2);
            i++;
        }
        double perJunkByte = (alloc[2] - alloc[0]) / (double) (unpacked[2] - unpacked[0]);
        log("A5-1", String.format("heap allocated per extra unpacked byte (4x vs 1x the parts): %.2f B;"
                + " a 10 MB upload of such parts unpacks to ~%,d MB", perJunkByte, 10L * 55));

        assertThat(perJunkByte).as("bytes of heap allocated per byte of unused parts").isLessThan(0.25);
    }

    @Test
    void a5_1_partsPastTheBudget_areRefused_onTheirOwnOrInsideAZip() throws Exception {
        User accountant = staff("accountant", FirmRole.ACCOUNTANT);
        String direct = "Budget direct " + run;
        String zipped = "Budget zipped " + run;
        byte[] xlsx = padded(direct, 8, (int) (15 * MIB));
        byte[] inner = padded(zipped, 8, (int) (15 * MIB));
        Map<String, byte[]> outer = new LinkedHashMap<>();
        outer.put("customers.xlsx", inner);
        byte[] zip = zip(outer);

        MvcResult r1 = listImport(accountant, firmA, "CUSTOMERS", "customers.xlsx",
                "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", xlsx);
        MvcResult r2 = listImport(accountant, firmA, "CUSTOMERS", "customers.zip", "application/zip", zip);
        int added1 = customersNamed(direct);
        int added2 = customersNamed(zipped);
        log("A5-1", String.format("accountant uploads an .xlsx of %,d B whose parts unpack to %,d MiB (8 x 15 MiB unused)"
                + " -> HTTP %d, customer added: %d; %s", xlsx.length, 120, status(r1), added1, r1.getResponse().getContentAsString()));
        log("A5-1", String.format("the same inside a .zip of %,d B (the zip's own cap counts the .xlsx at %,d B)"
                        + " -> HTTP %d, customer added: %d; %s", zip.length, inner.length, status(r2), added2,
                r2.getResponse().getContentAsString()));

        assertThat(status(r1)).as(".xlsx unpacking past the budget is refused").isGreaterThanOrEqualTo(400);
        assertThat(status(r2)).as("the same .xlsx inside a .zip is refused").isGreaterThanOrEqualTo(400);
        assertThat(added1 + added2).isZero();
        assertThat(r1.getResponse().getContentAsString()).contains("unpacked");
    }

    @Test
    void a5_1_aSheetListedManyTimes_isNotReadPastTheBudget() throws Exception {
        StringBuilder filler = new StringBuilder();
        java.util.Random random = new java.util.Random(7);
        while (filler.length() < MIB) filler.append("<!--").append(100_000 + random.nextInt(900_000)).append("-->");
        byte[] sheet = utf8("<worksheet xmlns=\"http://schemas.openxmlformats.org/spreadsheetml/2006/main\">" + filler
                + "<sheetData/></worksheet>");
        double[] ms = new double[2];
        int i = 0;
        for (int listed : new int[]{200, 800}) {
            Map<String, byte[]> parts = new LinkedHashMap<>(xlsxParts("", java.util.List.of("Name")));
            parts.put("xl/worksheets/sheet1.xml", sheet);
            StringBuilder book = new StringBuilder("<workbook xmlns=\"http://schemas.openxmlformats.org/spreadsheetml/2006/main\""
                    + " xmlns:r=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships\"><sheets>");
            for (int k = 1; k <= listed; k++) book.append("<sheet name=\"S").append(k).append("\" sheetId=\"").append(k).append("\" r:id=\"rId1\"/>");
            parts.put("xl/workbook.xml", utf8(book.append("</sheets></workbook>").toString()));
            byte[] file = zip(parts);
            excel(file); // warm up
            long t0 = System.nanoTime();
            Read read = excel(file);
            ms[i] = (System.nanoTime() - t0) / 1e6;
            log("A5-1", String.format("a 1 MiB sheet with no rows, listed %d times (upload %,d B): %.0f ms, problems %s",
                    listed, file.length, ms[i], read.problems()));
            i++;
        }
        log("A5-1", String.format("4x the listings: x%.1f the time", ms[1] / ms[0]));
        assertThat(ms[1] / ms[0]).as("time for 4x the listings of one sheet (capped, not growing)").isLessThan(2.0);
    }

    @Test
    void a5_1_partsReadWhole_areCappedTogether_butPicturesAreNot() throws Exception {
        // A 6 MiB workbook.xml.rels (relationships POI reads whole as it opens the package).
        Map<String, byte[]> parts = new LinkedHashMap<>(customerParts("Rels " + run));
        String rels = new String(parts.get("xl/_rels/workbook.xml.rels"), java.nio.charset.StandardCharsets.UTF_8);
        StringBuilder extra = new StringBuilder();
        java.util.Random random = new java.util.Random(11);
        for (int k = 0; extra.length() < 6 * MIB; k++) {
            extra.append("<Relationship Id=\"x").append(k).append("\" Type=\"http://e/").append(random.nextInt(1_000_000))
                    .append("\" Target=\"x/p").append(k).append(".xml\"/>");
        }
        parts.put("xl/_rels/workbook.xml.rels", utf8(rels.replace("</Relationships>", extra + "</Relationships>")));
        byte[] big = zip(parts);
        usedAfterGc();
        long peak0 = oldGenPeakReset();
        Read read = excel(big);
        long peak = oldGenPeak() - peak0;
        log("A5-1", String.format("a 6 MiB workbook.xml.rels (upload %,d B): %d rows, old-gen peak +%,d B, problems %s",
                big.length, read.rows().size(), peak, read.problems()));
        assertThat(read.problems().toString()).as("relationships past the cap for parts read whole are refused")
                .contains("too much besides its rows");

        // A 6 MiB picture is never parsed: the file is still read.
        Map<String, byte[]> withPicture = new LinkedHashMap<>(customerParts("Picture " + run));
        String types = new String(withPicture.get("[Content_Types].xml"), java.nio.charset.StandardCharsets.UTF_8);
        withPicture.put("[Content_Types].xml", utf8(types.replace("</Types>", "<Default Extension=\"png\" ContentType=\"image/png\"/></Types>")));
        withPicture.put("xl/media/image1.png", junk((int) (6 * MIB)));
        Read pictured = excel(zip(withPicture));
        log("A5-1", String.format("a workbook with a 6 MiB picture: %d rows, problems %s", pictured.rows().size(), pictured.problems()));
        assertThat(pictured.problems()).isEmpty();
        assertThat(pictured.rows()).hasSize(2);
    }

    private int customersNamed(String name) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM customers WHERE shop_id = ? AND name = ?",
                Integer.class, firmA.getId(), name);
    }
}
