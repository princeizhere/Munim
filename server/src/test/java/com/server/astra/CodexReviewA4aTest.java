package com.server.astra;

import com.server.ai.AiUsage;
import com.server.ai.AnswerSchema;
import com.server.ai.VisionModel;
import com.server.importing.ColumnMapping;
import com.server.importing.DocKind;
import com.server.importing.ImportRow;
import com.server.importing.ImportTarget;
import com.server.importing.InterpretedRows;
import com.server.importing.RawDocument;
import com.server.importing.RawTable;
import com.server.importing.VisionRead;
import com.server.importing.read.UniversalFileReader;
import com.server.importing.rows.DocShapes;
import com.server.importing.rows.PartyRows;
import com.server.importing.rows.ProductRows;
import com.server.importing.vision.VisionDocuments;
import com.server.repository.AiReadRepository;
import com.server.security.UserPrincipal;
import com.server.service.ImportJobs;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.json.JsonMapper;

import java.lang.management.ManagementFactory;
import java.lang.reflect.Field;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** Codex review of 4 Nov, part "4-import-ai" (A4a): the file readers and row interpreters. Plain JUnit. */
class CodexReviewA4aTest {

    /** Row 0 is the headings; each column's field. */
    private static ColumnMapping mapping(ImportTarget target, RawTable table, String... fields) {
        List<String> headings = table.cells().get(0);
        List<ColumnMapping.Column> columns = new ArrayList<>();
        for (int i = 0; i < fields.length; i++) {
            columns.add(new ColumnMapping.Column(i, headings.get(i), fields[i], 1.0, "test", null));
        }
        return new ColumnMapping(target, 0, 0, 1, 1, table.cells().size(), columns, 1.0, ColumnMapping.Level.OK,
                ColumnMapping.Source.DICTIONARY, null, List.of(), List.of());
    }

    private static RawTable table(List<List<String>> cells) {
        return new RawTable("t", 1, cells, null, List.of(), List.of());
    }

    // 1. A small page of nested tables, each cell rowspan=1000 colspan=60: what it takes is bounded.
    @Test
    void htmlRowspans_areBoundedBeforeTheyAreTaken() {
        StringBuilder page = new StringBuilder("<html><body>");
        for (int i = 0; i < 60; i++) page.append("<table><tr><td rowspan=1000 colspan=60>a</td><td>");
        byte[] bytes = page.toString().getBytes(StandardCharsets.UTF_8);
        assertThat(bytes.length).isLessThan(4_000);
        com.sun.management.ThreadMXBean mx = (com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean();
        long before = mx.getCurrentThreadAllocatedBytes();
        new UniversalFileReader().read(bytes, "stock.html", "text/html");
        long taken = mx.getCurrentThreadAllocatedBytes() - before;
        // Unbounded: 60 × 999 × 60 = 3.6 million columns held (well over 100 MB); bounded, a few MB.
        assertThat(taken).as("bytes allocated reading a %d-byte page", bytes.length).isLessThan(64L * 1024 * 1024);
    }

    // 2. Many <script> tags never closed: read in linear time, not one rescan of the rest per tag.
    @Test
    void htmlScriptsNeverClosed_areStrippedInLinearTime() {
        String page = "<html><body><table><tr><td>Rice</td><td>10</td></tr></table>" + "<script>".repeat(150_000);
        byte[] bytes = page.getBytes(StandardCharsets.UTF_8);
        assertThat(bytes.length).isLessThan(10_000_000);
        RawDocument doc = assertTimeoutPreemptively(Duration.ofSeconds(10),
                () -> new UniversalFileReader().read(bytes, "stock.html", "text/html"));
        assertThat(doc.tables()).isNotEmpty();
        assertThat(doc.tables().get(0).cells().get(0)).containsExactly("Rice", "10");
    }

    // 3. A bill-wise customer list: Sharma 1000 Dr and Sharma 200 Cr owe 800 together.
    @Test
    void billWiseCreditRows_areNettedBeforeTheBalanceIsClamped() {
        RawTable t = table(List.of(List.of("Name", "Balance"), List.of("Sharma", "1000 Dr"), List.of("Sharma", "200 Cr"),
                List.of("Patel", "300 Cr")));
        InterpretedRows read = new PartyRows().rows(t, mapping(ImportTarget.CUSTOMERS, t, "name", "balance"));
        ImportRow sharma = read.rows().stream().filter(r -> "Sharma".equals(r.values().get("name"))
                && r.status() != ImportRow.Status.SKIPPED_TOTAL).findFirst().orElseThrow();
        assertThat((BigDecimal) sharma.values().get("balance")).isEqualByComparingTo("800");
        // An account's advance still starts at 0, with its note.
        ImportRow patel = read.rows().stream().filter(r -> "Patel".equals(r.values().get("name"))).findFirst().orElseThrow();
        assertThat((BigDecimal) patel.values().get("balance")).isEqualByComparingTo("0");
        assertThat(patel.notes()).anyMatch(n -> n.startsWith("It has an advance of"));
        for (ImportRow r : read.rows()) {
            if (r.values().get("balance") instanceof BigDecimal b) assertThat(b.signum()).isGreaterThanOrEqualTo(0);
        }
    }

    // F3 (second review, R3 P3). An unread supplier row fixed by hand to 200 Dr (read again with no
    // finish) is an advance: its balance starts at 0, with the note, as a row read with the file's is.
    @Test
    void f3_3_rowFixedToAnAdvance_startsAtZeroWithItsNote() {
        ImportRow unread = new ImportRow(0, 0, ImportRow.Status.UNREAD, Map.of("name", "Gupta Traders"), List.of(), List.of(), null);
        ImportRow fixed = new PartyRows().fix(ImportTarget.SUPPLIERS, unread, Map.of("balance", "200 Dr"));
        assertThat(fixed.status()).isNotEqualTo(ImportRow.Status.UNREAD);
        assertThat((BigDecimal) fixed.values().get("balance")).isEqualByComparingTo("0");
        assertThat(fixed.notes()).anyMatch(n -> n.startsWith("It has an advance of"));
    }

    // 4. A stock list of Item, Qty, Sale Price, each qty 1, isn't an invoice: the rate cell isn't an amount.
    @Test
    void stockListWithQtyOne_isNotAnInvoice() {
        RawTable t = table(List.of(List.of("Item", "Qty", "Sale Price"), List.of("Rice", "1", "50"),
                List.of("Dal", "1", "80"), List.of("Sugar", "1", "45")));
        ColumnMapping m = mapping(ImportTarget.PRODUCTS, t, "name", "qty", "sale_price");
        DocShapes.Shape shape = DocShapes.of(t, m, new ProductRows().rows(t, m));
        assertThat(shape.docKind()).isEqualTo(DocKind.STOCK_LIST);
        // A real invoice at qty 1 (its own Amount column) still is one.
        RawTable inv = table(List.of(List.of("Item", "Qty", "Rate", "Amount"), List.of("Rice", "1", "50", "50"),
                List.of("Dal", "1", "80", "80")));
        ColumnMapping im = mapping(ImportTarget.PRODUCTS, inv, "name", "qty", "cost_price", null);
        assertThat(DocShapes.of(inv, im, new ProductRows().rows(inv, im)).docKind()).isEqualTo(DocKind.INVOICE);
    }

    // 5. One ZIP of 12 photos: the first 10 are read, and the other two are named as not read.
    @Test
    void photoBundleOverTheLimit_saysWhatWasNotRead() {
        VisionModel model = new VisionModel() {
            public String name() { return "test"; }
            public boolean configured() { return true; }
            public String read(byte[] image, String type, String prompt, String instruction, int tokens, AnswerSchema schema) {
                return "{\"rows\":[{\"name\":\"Item " + image[0] + "\",\"category\":null,\"company\":null,\"unit\":null,"
                        + "\"qty\":null,\"sale_price\":" + (10 * image[0]) + ",\"wholesale_price\":null,\"cost_price\":null,"
                        + "\"godown\":null,\"barcode\":null,\"readable\":true,\"text\":null}],"
                        + "\"doc_kind\":\"price_list\",\"headings_seen\":[]}";
            }
        };
        AiReadRepository reads = mock(AiReadRepository.class);
        AiUsage usage = mock(AiUsage.class);
        try {
            when(usage.call(any())).thenAnswer(inv -> ((AiUsage.Work<?, ?>) inv.getArgument(0)).run());
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
        when(reads.findFirstByShopIdAndSha256AndTargetAndPromptVersion(anyLong(), anyString(), any(), anyString()))
                .thenReturn(Optional.empty());
        when(reads.save(any())).thenAnswer(inv -> inv.getArgument(0));
        List<RawDocument.PageImage> images = new ArrayList<>();
        for (byte i = 1; i <= 12; i++) images.add(new RawDocument.PageImage(i, new byte[]{i}, "image/jpeg", 1200, 1600));
        RawDocument zip = new RawDocument("photos.zip", "e".repeat(64), RawDocument.Format.JPEG, RawDocument.Kind.IMAGE, 12,
                List.of(), "", images, List.of());
        VisionRead vr = new VisionDocuments(model, reads, usage, 12000).read(zip, ImportTarget.PRODUCTS, 7L);
        assertThat(vr.notes()).anyMatch(n -> n.contains("11") && n.contains("12") && n.contains("not read"));
    }

    // 6. A finished job lets go of its work (and the upload it holds); only its answer is kept.
    @Test
    void finishedImportJob_releasesItsWork() throws Exception {
        ImportJobs jobs = new ImportJobs(mock(JdbcTemplate.class), JsonMapper.builder().build(), 1, 1, 8);
        byte[] upload = new byte[1024];
        jobs.run(new UserPrincipal(1L, 1L, "OWNER", true), ImportJobs.Kind.PRODUCTS, 10, p -> Map.of("saved", upload.length));
        Field f = ImportJobs.class.getDeclaredField("jobs");
        f.setAccessible(true);
        Map<?, ?> all = (Map<?, ?>) f.get(jobs);
        assertThat(all).hasSize(1);
        Object job = all.values().iterator().next();
        Field status = job.getClass().getDeclaredField("status");
        status.setAccessible(true);
        assertThat(status.get(job).toString()).isEqualTo("DONE");
        Field ended = job.getClass().getDeclaredField("endedAt");
        ended.setAccessible(true);
        for (int i = 0; i < 200 && ended.get(job) == null; i++) Thread.sleep(10);
        assertThat(ended.get(job)).isNotNull();
        Field work = job.getClass().getDeclaredField("work");
        work.setAccessible(true);
        assertThat(work.get(job)).as("the finished job's work closure").isNull();
    }

    /**
     * G3 (third review, R3 P2): earlier tables use up the page's rowspan budget; a later Item/Qty/Price
     * table's two-row Qty cell still keeps its column in the second row, so Wheat's 60 stays its price.
     */
    @Test
    void g3_1_rowspanPastTheBudgetStillKeepsItsColumn() {
        // Four tables of one rowspan=1000 colspan=60 cell (59,940 each) use up the page's 200,000.
        String page = "<html><body>" + "<table><tr><td rowspan=1000 colspan=60>big</td></tr></table>".repeat(4)
                + "<table><tr><th>Item</th><th>Qty</th><th>Price</th></tr>"
                + "<tr><td>Rice</td><td rowspan=2>10</td><td>50</td></tr>"
                + "<tr><td>Wheat</td><td>60</td></tr></table></body></html>";
        RawDocument doc = new UniversalFileReader().read(page.getBytes(StandardCharsets.UTF_8), "stock.html", "text/html");
        List<String> wheat = doc.tables().stream().flatMap(t -> t.cells().stream())
                .filter(row -> !row.isEmpty() && "Wheat".equals(row.get(0))).findFirst().orElseThrow();
        assertThat(wheat).as("Wheat's row: Item, Qty, Price").hasSizeGreaterThanOrEqualTo(3);
        assertThat(wheat.get(1)).as("Wheat's qty (under the two-row 10)").isNotEqualTo("60");
        assertThat(wheat.get(2)).as("Wheat's price").isEqualTo("60");
    }
}
