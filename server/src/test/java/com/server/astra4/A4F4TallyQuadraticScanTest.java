package com.server.astra4;

import com.server.dto.importer.ImportPreview;
import com.server.model.FirmRole;
import com.server.model.User;
import com.server.service.TallyXmlReader;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MvcResult;

import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * A4-4 (medium, older): for every master start tag, TallyXmlReader searches the rest of the whole
 * document for its end tag; when there is none it moves on by one tag and searches again. A file
 * of {@code <LEDGER>} repeated with no end tags makes the work grow with the square of its size
 * (1,000,000 tags = 8 MB, under the 10 MB upload limit).
 * <p>
 * Safe here: only 2,000–8,000 tags (16–64 KB); the 8 MB time is extrapolated.
 * <p>
 * Correct behaviour: reading time grows about linearly with the file. Four times the tags should
 * take about four times as long (allowing noise: under 8x), not ~16x.
 */
class A4F4TallyQuadraticScanTest extends A4TestBase {

    private static byte[] unterminated(int tags) {
        return "<LEDGER>".repeat(tags).getBytes(StandardCharsets.UTF_8);
    }

    private static byte[] terminated(int tags) {
        return "<LEDGER></LEDGER>".repeat(tags).getBytes(StandardCharsets.UTF_8);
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
    void a4_4_unterminatedMasters_readInLinearTime() {
        TallyXmlReader reader = new TallyXmlReader();
        time(reader, unterminated(2000)); // warm up
        time(reader, unterminated(2000));

        double t1 = time(reader, unterminated(2000));
        double t2 = time(reader, unterminated(4000));
        double t4 = time(reader, unterminated(8000));
        double closed = time(reader, terminated(8000));
        log("A4-4", String.format("unterminated <LEDGER> x2000 (16 KB): %.1f ms", t1));
        log("A4-4", String.format("unterminated <LEDGER> x4000 (32 KB): %.1f ms (x%.1f for 2x input)", t2, t2 / t1));
        log("A4-4", String.format("unterminated <LEDGER> x8000 (64 KB): %.1f ms (x%.1f for 4x input)", t4, t4 / t1));
        log("A4-4", String.format("control: closed <LEDGER></LEDGER> x8000 (136 KB): %.1f ms", closed));
        double projectedS = t4 * Math.pow(1_000_000 / 8000.0, 2) / 1000;
        log("A4-4", String.format("projected for x1,000,000 (8 MB, one upload): ~%.0f s (~%.1f h) of one CPU",
                projectedS, projectedS / 3600));

        assertThat(t4 / t1).as("4x the tags must cost about 4x the time, not ~16x").isLessThan(8.0);
    }

    @Test
    void a4_4_reachableByAnAccountant_onCustomersBulkImport() throws Exception {
        User accountant = staff("accountant", FirmRole.ACCOUNTANT);
        new TallyXmlReader().read(unterminated(2000), "warm.xml");
        long t0 = System.nanoTime();
        MvcResult r = listImport(accountant, firmA, "CUSTOMERS", "Master.xml", "text/xml",
                unterminated(8000));
        double ms = (System.nanoTime() - t0) / 1e6;
        log("A4-4", String.format("accountant the customers import (x8000 unterminated, 64 KB) -> HTTP %d after %.0f ms: %s",
                status(r), ms, r.getResponse().getContentAsString()));
        // Reached and read (a 400 saying no masters were found), not refused before reading.
        assertThat(status(r)).isNotIn(401, 403);
    }
}
