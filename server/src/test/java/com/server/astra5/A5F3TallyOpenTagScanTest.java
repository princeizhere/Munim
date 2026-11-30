package com.server.astra5;

import com.server.dto.importer.ImportPreview;
import com.server.model.FirmRole;
import com.server.model.User;
import com.server.service.TallyXmlReader;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MvcResult;

import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * A5-3 (medium): TallyXmlReader found each master's start tag with the regex
 * {@code <(LEDGER|...)(?=[\s>/])[^>]*>}. When a start tag never closes (no {@code >} anywhere
 * after it), {@code [^>]*} runs to the end of the file before failing, and the search then
 * starts again one candidate later: a file of {@code <LEDGER } repeated takes time growing with
 * the square of its size. This happens before the round-4 cache of unended masters is reached.
 * <p>
 * Safe here: 2,000 to 8,000 such tags (16 to 64 KB); the 10 MB time is extrapolated.
 * <p>
 * Correct behaviour: reading time grows about linearly: four times the tags take about four
 * times as long (allowing noise: under 8x), not ~16x.
 */
class A5F3TallyOpenTagScanTest extends A5TestBase {

    private static byte[] unfinished(int tags) {
        return "<LEDGER ".repeat(tags).getBytes(StandardCharsets.UTF_8);
    }

    /** Best of 3 runs, in ms. */
    private static double time(TallyXmlReader reader, byte[] file) {
        long best = Long.MAX_VALUE;
        for (int i = 0; i < 3; i++) {
            long t0 = System.nanoTime();
            ImportPreview p = reader.read(file, "Master.xml");
            best = Math.min(best, System.nanoTime() - t0);
            assertThat(p).isNotNull();
        }
        return best / 1e6;
    }

    @Test
    void a5_3_unfinishedStartTags_readInLinearTime() {
        TallyXmlReader reader = new TallyXmlReader();
        time(reader, unfinished(2000)); // warm up
        time(reader, unfinished(2000));

        double t1 = time(reader, unfinished(2000));
        double t2 = time(reader, unfinished(4000));
        double t4 = time(reader, unfinished(8000));
        log("A5-3", String.format("'<LEDGER ' x2000 (16 KB): %.1f ms", t1));
        log("A5-3", String.format("'<LEDGER ' x4000 (32 KB): %.1f ms (x%.1f for 2x input)", t2, t2 / t1));
        log("A5-3", String.format("'<LEDGER ' x8000 (64 KB): %.1f ms (x%.1f for 4x input)", t4, t4 / t1));
        double projectedS = t4 * Math.pow(1_250_000 / 8000.0, 2) / 1000;
        log("A5-3", String.format("if quadratic, x1,250,000 (10 MB, one upload): ~%.0f s (~%.1f h) of one CPU",
                projectedS, projectedS / 3600));

        assertThat(t4 / t1).as("4x the tags must cost about 4x the time, not ~16x").isLessThan(8.0);
    }

    @Test
    void a5_3_reachableByAnAccountant_onCustomersBulkImport() throws Exception {
        User accountant = staff("accountant", FirmRole.ACCOUNTANT);
        new TallyXmlReader().read(unfinished(2000), "warm.xml");
        long t0 = System.nanoTime();
        MvcResult r = listImport(accountant, firmA, "CUSTOMERS", "Master.xml", "text/xml", unfinished(8000));
        double ms = (System.nanoTime() - t0) / 1e6;
        log("A5-3", String.format("accountant the customers import ('<LEDGER ' x8000, 64 KB) -> HTTP %d after %.0f ms: %s",
                status(r), ms, r.getResponse().getContentAsString()));
        // Reached and read (a 400 saying no masters were found), not refused before reading.
        assertThat(status(r)).isNotIn(401, 403);
    }
}
