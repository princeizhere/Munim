package com.server.astra5;

import org.junit.jupiter.api.Test;

import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Random;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * A5-2 (high): the streaming .xlsx reader trusted the sheet's own row and column numbers as its
 * limits. Its 50,000-row check looked at the row number the file gives, but every row was added:
 * a file that repeats row 2 (or goes back to it) is read as that many rows. The same for the
 * 60-column check within a row. And every cell that used a long shared string got its own
 * 2,000-character copy, so short references in the sheet held ~2 KB each.
 * <p>
 * Safe here: sheets of 60,000 repeated rows, a row of 5,000 repeated cells, and 3,000 to 12,000
 * references to one 32,000-character shared string (at most ~50 MB with the old reader). Each
 * row or cell carries an XML comment of random digits, so the sheet doesn't deflate past the 100x
 * POI refuses as a zip bomb.
 * <p>
 * Correct behaviour: at most 50,000 rows and 60 cells a row are kept whatever numbers the file
 * gives (a repeated or earlier row or cell is not added again), and a long shared string is cut
 * once and shared, so the heap the rows hold doesn't grow by ~2 KB for each reference.
 */
class A5F2SheetCoordinatesTest extends A5TestBase {

    private static final String HEAD = "<row r=\"1\"><c r=\"A1\" t=\"s\"><v>0</v></c><c r=\"B1\" t=\"s\"><v>1</v></c></row>";
    private final Random random = new Random(5);

    /** An XML comment of random digits: the reader skips it; it keeps the sheet from deflating like a zip bomb. */
    private String noise() {
        return "<!--" + (100_000 + random.nextInt(900_000)) + "-->";
    }

    @Test
    void a5_2_repeatedAndEarlierRowNumbers_dontPassTheRowLimit() throws Exception {
        StringBuilder sheet = new StringBuilder(HEAD);
        for (int i = 0; i < 60_000; i++) {
            int r = i % 2 == 0 ? 3 : 2; // row 3, then back to row 2, again and again
            sheet.append("<row r=\"").append(r).append("\"><c r=\"A").append(r).append("\" t=\"s\"><v>2</v></c></row>").append(noise());
        }
        byte[] file = zip(xlsxParts(sheet.toString(), List.of("Name", "Mobile", "Repeated " + run)));
        Read read = excel(file);
        log("A5-2", String.format("sheet with 60,000 <row> elements numbered only 3 and 2 (upload %,d B): read as %,d rows"
                + " (limit 50,000), problems %s", file.length, read.rows().size(), read.problems()));

        assertThat(read.rows().size()).as("rows kept for a sheet that only has rows 1 to 3").isLessThanOrEqualTo(50_000);
    }

    @Test
    void a5_2_repeatedCellNumbers_dontPassTheColumnLimit() throws Exception {
        StringBuilder row = new StringBuilder("<row r=\"2\">");
        for (int i = 0; i < 5_000; i++) row.append("<c r=\"A2\" t=\"s\"><v>2</v></c>").append(noise());
        byte[] file = zip(xlsxParts(HEAD + row.append("</row>"), List.of("Name", "Mobile", "Cell " + run)));
        Read read = excel(file);
        log("A5-2", String.format("row 2 with 5,000 cells all numbered A2: read as %,d cells (limit 60)",
                read.rows().get(1).size()));

        assertThat(read.rows().get(1).size()).as("cells kept in one row").isLessThanOrEqualTo(60);
    }

    /** Characters held by the rows, each distinct String counted once (what the heap really keeps). */
    private static long distinctChars(List<List<String>> rows) {
        Set<String> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        long chars = 0;
        for (List<String> row : rows) for (String s : row) if (seen.add(s)) chars += s.length();
        return chars;
    }

    @Test
    void a5_2_aLongSharedString_isKeptOnce_notOncePerReference() throws Exception {
        String longText = "x".repeat(32_000);
        excel(zip(xlsxParts(HEAD, List.of("Name", "Mobile")))); // warm up

        long[] refs = new long[3];
        long[] held = new long[3];
        int i = 0;
        for (int rows : new int[]{50, 100, 200}) {
            StringBuilder sheet = new StringBuilder(HEAD);
            for (int r = 2; r < rows + 2; r++) {
                sheet.append("<row r=\"").append(r).append("\">");
                for (int c = 0; c < 60; c++) {
                    sheet.append("<c t=\"s\"><v>2</v></c>").append(noise()); // no r: each cell is the next one
                }
                sheet.append("</row>");
            }
            byte[] file = zip(xlsxParts(sheet.toString(), List.of("Name", "Mobile", longText)));
            long before = usedAfterGc();
            Read read = excel(file);
            held[i] = usedAfterGc() - before;
            refs[i] = rows * 60L;
            long cells = read.rows().stream().mapToLong(List::size).sum();
            log("A5-2", String.format("%,d references to one 32,000-char shared string (upload %,d B): %,d cells read,"
                            + " distinct text held %,d chars, heap held ~%,d B (~%,d B per reference), problems %s",
                    refs[i], file.length, cells, distinctChars(read.rows()), held[i], held[i] / refs[i], read.problems()));
            assertThat(read.rows()).isNotEmpty(); // keeps the rows reachable until measured
            i++;
        }
        double perRef = (held[2] - held[0]) / (double) (refs[2] - refs[0]);
        log("A5-2", String.format("extra heap per extra reference: ~%.0f B; a 16 MB sheet holds ~%,d such references"
                + " (~25 B each), i.e. ~%,d MB", perRef, 16L * 1024 * 1024 / 25, (long) (perRef * 16 * 1024 * 1024 / 25) / (1024 * 1024)));

        // Kept once, not once per reference: a copy each would be ~32,000 B a reference. Heap readings after a
        // GC wobble by machine (CI, 22 Nov 2026: ~234 B), so the bound is 2,000 B, still 16× under a copy each.
        assertThat(perRef).as("heap held per reference to a long shared string").isLessThan(2_000);
    }
}
