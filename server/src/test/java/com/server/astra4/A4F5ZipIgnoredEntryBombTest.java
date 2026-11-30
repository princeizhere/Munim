package com.server.astra4;

import com.server.model.FirmRole;
import com.server.model.User;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MvcResult;

import java.io.ByteArrayOutputStream;
import java.lang.management.ManagementFactory;
import java.nio.charset.StandardCharsets;
import java.util.zip.Deflater;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * A4-5 (medium, older): an uploaded zip may expand to at most 25 MiB (120 MiB when this was found), but only the entry that is
 * imported is counted. An entry it skips (here {@code ignored.bin}) is still fully decompressed,
 * because {@code ZipInputStream.getNextEntry()} drains the previous entry, and none of it counts.
 * <p>
 * Safe here: the ignored entry is 128, 256 and 512 MiB of zeros (compressed to well under 1 MB);
 * nothing of it is kept in memory, on either side.
 * <p>
 * Correct behaviour: a zip whose entries expand past the cap is refused, and decompression
 * stops at the cap, so the time spent doesn't keep growing with the ignored entry.
 */
class A4F5ZipIgnoredEntryBombTest extends A4TestBase {

    private static final long MIB = 1024L * 1024;

    /** ignored.bin = {@code mib} MiB of zeros, then a tiny Master.xml with one customer. */
    private static byte[] bomb(long mib, String customer) throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(bytes)) {
            zip.setLevel(Deflater.BEST_COMPRESSION);
            zip.putNextEntry(new ZipEntry("ignored.bin"));
            byte[] zeros = new byte[(int) MIB];
            for (long i = 0; i < mib; i++) zip.write(zeros);
            zip.closeEntry();
            zip.putNextEntry(new ZipEntry("Master.xml"));
            zip.write(("<ENVELOPE><LEDGER NAME=\"" + customer + "\"><PARENT>Sundry Debtors</PARENT></LEDGER></ENVELOPE>")
                    .getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
        }
        return bytes.toByteArray();
    }

    private int customersNamed(String name) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM customers WHERE shop_id = ? AND name = ?",
                Integer.class, firmA.getId(), name);
    }

    @Test
    void a4_5_ignoredZipEntry_countsTowardsTheCap() throws Exception {
        User accountant = staff("accountant", FirmRole.ACCOUNTANT);
        com.sun.management.ThreadMXBean mx = (com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean();

        // Warm up the import path with a harmless zip (1 MiB ignored entry).
        listImport(accountant, firmA, "CUSTOMERS", "warm.zip", "application/zip",
                bomb(1, "Warm " + run));

        boolean allRefused = true;
        double firstMs = 0;
        for (long mib : new long[]{128, 256, 512}) {
            String name = "Bomb customer " + mib + " " + run;
            byte[] zip = bomb(mib, name);
            long cpu0 = mx.getCurrentThreadCpuTime();
            long t0 = System.nanoTime();
            MvcResult r = listImport(accountant, firmA, "CUSTOMERS", "bomb.zip", "application/zip", zip);
            double ms = (System.nanoTime() - t0) / 1e6;
            double cpuMs = (mx.getCurrentThreadCpuTime() - cpu0) / 1e6;
            if (firstMs == 0) firstMs = ms;
            int added = customersNamed(name);
            log("A4-5", String.format("zip %,d B (ignored entry %d MiB = %,d B of zeros, %.0fx the old 120 MiB cap)"
                            + " -> HTTP %d in %.0f ms (CPU %.0f ms, x%.1f of the first); customer added: %d; %s",
                    zip.length, mib, mib * MIB, mib / 120.0, status(r), ms, cpuMs, ms / firstMs, added,
                    r.getResponse().getContentAsString()));
            if (status(r) < 400 || added > 0) allRefused = false;
        }
        log("A4-5", "deflate peaks near 1030:1, so a 10 MB upload can carry ~10 GiB of zeros in an ignored entry");

        assertThat(allRefused)
                .as("a zip that expands past the cap (counting every entry) must be refused")
                .isTrue();
    }
}
