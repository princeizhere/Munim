package com.server.importing.vision;

import com.server.ai.AiUsage;
import com.server.ai.AnswerSchema;
import com.server.ai.TextModel;
import com.server.importing.RawTable;
import com.server.ai.VisionModel;
import com.server.dto.columns.ColumnDef;
import com.server.importing.ImportTarget;
import com.server.importing.RawDocument;
import com.server.importing.VisionRead;
import com.server.model.AiRead;
import com.server.repository.AiReadRepository;
import com.server.service.FirmColumnsService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * A supplier's bill read with the firm's own Products columns (owner, 22 Nov 2026): the AI is told their
 * names and kinds, and what it reads for each line (only what's printed) comes back on the read by line.
 * A firm with no columns of its own is asked nothing more; another firm's columns are never asked for.
 * The vision model is a stand-in (no live call), as for both providers: the request and answer shapes are
 * the shared {@code bill-image} ones.
 */
class OwnColumnsVisionTest {

    private final VisionModel model = mock(VisionModel.class);
    private final AiReadRepository reads = mock(AiReadRepository.class);
    private final AiUsage usage = mock(AiUsage.class);
    private final FirmColumnsService columns = mock(FirmColumnsService.class);
    private final List<AiRead> kept = new ArrayList<>();
    private VisionDocuments vision;

    private static final String ANSWER = """
            {"doc_kind": "invoice", "headings_seen": ["Item", "Batch", "Exp", "Qty", "Rate"], "rows": [
              {"product": "CERELAC STG1 WHEAT APPLE 300G", "short_name": "Cerelac 1", "quantity": 48, "unit": "PC",
               "price": 172.5, "discount_percent": null, "amount": 8280, "mrp": null, "pieces_per_unit": null,
               "own": [{"column": "Batch no.", "value": "4521KX"}, {"column": "Expiry", "value": "08/27"}]},
              {"product": "MAGGI MASALA 70G", "short_name": "Maggi", "quantity": 10, "unit": "PC",
               "price": 12, "discount_percent": null, "amount": 120, "mrp": null, "pieces_per_unit": null,
               "own": []}
            ]}""";

    @BeforeEach
    void setUp() throws Exception {
        when(model.configured()).thenReturn(true);
        when(usage.call(any())).thenAnswer(inv -> ((AiUsage.Work<?, ?>) inv.getArgument(0)).run());
        when(reads.findFirstByShopIdAndSha256AndTargetAndPromptVersion(anyLong(), anyString(), any(), anyString()))
                .thenAnswer(inv -> kept.stream().filter(r -> r.getShopId().equals(inv.getArgument(0))
                        && r.getSha256().equals(inv.getArgument(1)) && r.getTarget() == inv.getArgument(2)
                        && r.getPromptVersion().equals(inv.getArgument(3))).findFirst());
        when(reads.save(any())).thenAnswer(inv -> {
            AiRead r = inv.getArgument(0);
            if (!kept.contains(r)) kept.add(r);
            return r;
        });
        when(model.read(any(), anyString(), anyString(), anyString(), anyInt(), any())).thenReturn(ANSWER);
        when(columns.mine(7L, "products")).thenReturn(List.of(
                new ColumnDef("c1", "Batch no.", "text", null, false, null),
                new ColumnDef("c2", "Expiry", "date", null, false, null)));
        when(columns.mine(8L, "products")).thenReturn(List.of());
        vision = new VisionDocuments(model, reads, usage, 12000);
        vision.setColumns(columns);
    }

    private static RawDocument photo() {
        byte[] bytes = {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, 1, 2, 3};
        return new RawDocument("bill.jpg", "sha-own-columns", RawDocument.Format.JPEG, RawDocument.Kind.IMAGE, 1, List.of(), "",
                List.of(new RawDocument.PageImage(1, bytes, "image/jpeg", 1600, 1178)), List.of());
    }

    private String instructionSent() throws Exception {
        ArgumentCaptor<String> said = ArgumentCaptor.forClass(String.class);
        verify(model, times(1)).read(any(), anyString(), anyString(), said.capture(), anyInt(), any());
        return said.getValue();
    }

    @Test
    void theBillIsAskedForTheFirmsOwnColumns_andWhatsReadComesBackByLine() throws Exception {
        VisionRead vr = vision.read(photo(), ImportTarget.PURCHASE_LINES, 7L);

        String said = instructionSent();
        assertThat(said).contains("\"Batch no.\" (text)").contains("\"Expiry\" (a date)").contains("never guess");
        assertThat(vr.own()).containsOnlyKeys(0);
        assertThat(vr.own().get(0)).containsExactlyInAnyOrderEntriesOf(Map.of("Batch no.", "4521KX", "Expiry", "08/27"));
        // By key, checked against each column's kind, as the import puts them on the line.
        assertThat(FirmColumnsService.byName(columns.mine(7L, "products"), vr.own().get(0)))
                .containsEntry("c1", "4521KX").containsEntry("c2", "2027-08-31");
    }

    @Test
    void aFirmWithNoOwnColumnsIsAskedNothingMore_andKeepsItsOwnRead() throws Exception {
        vision.read(photo(), ImportTarget.PURCHASE_LINES, 8L);
        assertThat(instructionSent()).doesNotContain("own columns");
        // The read is kept under the plain version; firm 7's (with its columns) under another.
        vision.read(photo(), ImportTarget.PURCHASE_LINES, 7L);
        assertThat(kept).hasSize(2);
        assertThat(kept.get(0).getPromptVersion()).doesNotContain("+");
        assertThat(kept.get(1).getPromptVersion()).isNotEqualTo(kept.get(0).getPromptVersion()).hasSizeLessThanOrEqualTo(40);
    }

    /**
     * Found reading real bills with Sarvam (22 Nov 2026): with "own" in every bill's schema, a firm without own
     * columns had its read cut off and failed. Only a read that names the firm's columns sends the "own" list;
     * every other read sends the schema exactly as before (the bill-from-photo on Billing and dues too).
     */
    @Test
    void onlyAReadOfAFirmsOwnColumns_sendsTheOwnList() throws Exception {
        vision.read(photo(), ImportTarget.PURCHASE_LINES, 8L);
        vision.read(photo(), ImportTarget.PURCHASE_LINES, 7L);
        ArgumentCaptor<AnswerSchema> sent = ArgumentCaptor.forClass(AnswerSchema.class);
        verify(model, times(2)).read(any(), anyString(), anyString(), anyString(), anyInt(), sent.capture());
        assertThat(schemaText(sent.getAllValues().get(0))).doesNotContain("\"own\"");
        assertThat(schemaText(sent.getAllValues().get(1))).contains("\"own\"");
        for (AnswerSchema plain : List.of(AnswerSchema.BILL_PHOTO, AnswerSchema.DUES_PHOTO, AnswerSchema.IMPORT_BILL_PHOTO,
                AnswerSchema.IMPORT_PRODUCTS_PHOTO, AnswerSchema.IMPORT_PARTIES_PHOTO, AnswerSchema.IMPORT_DUES_PHOTO)) {
            assertThat(schemaText(plain)).as(plain.kind()).doesNotContain("\"own\"");
            assertThat(schemaText(plain.withOwn())).as(plain.kind()).contains("\"own\"");
            assertThat(plain.withOwn().key()).isEqualTo(plain.key());
        }
    }

    private static String schemaText(AnswerSchema s) {
        return String.valueOf(s.responseFormat());
    }

    @Test
    void aBillsTextIsAskedTheSame() throws Exception {
        TextModel text = mock(TextModel.class);
        when(text.configured()).thenReturn(true);
        when(text.importModel()).thenReturn("stub");
        List<String> sent = new ArrayList<>();
        when(text.importChat(anyString(), anyString(), anyInt(), any(), any())).thenAnswer(inv -> {
            sent.add(inv.getArgument(1));
            return ANSWER;
        });
        VisionDocuments texts = new VisionDocuments(mock(VisionModel.class), reads, usage, 12000, 5, text, 100, 4, 16000, 5000);
        texts.setColumns(columns);
        RawDocument csv = new RawDocument("b.csv", "sha-own-text", RawDocument.Format.CSV, RawDocument.Kind.TEXT, 1,
                List.of(RawTable.of("b.csv", List.of(List.of("Item", "Batch", "Exp", "Qty", "Rate"),
                        List.of("CERELAC STG1 WHEAT APPLE 300G", "4521KX", "08/27", "48", "172.50")))),
                "", List.of(), List.of());

        VisionRead vr = texts.readText(csv, ImportTarget.PURCHASE_LINES, 7L);

        assertThat(sent).hasSize(1);
        assertThat(sent.get(0)).contains("\"Batch no.\" (text)").contains("\"Expiry\" (a date)");
        assertThat(vr.own().get(0)).containsEntry("Batch no.", "4521KX").containsEntry("Expiry", "08/27");
    }

    /**
     * Found reading a real products CSV (22 Nov 2026): with the firm's own columns, the text read's version
     * ("t:import-products-photo@…" and its columns' part) was 41 letters, longer than ai_reads.prompt_version's
     * 40, so the read was never kept: every import of the file paid for the AI again. Every target's photo
     * and text reads now keep a version that fits, and that differs from the firm without own columns'.
     */
    @Test
    void everyReadWithOwnColumns_isKeptUnderAVersionThatFits() throws Exception {
        TextModel text = mock(TextModel.class);
        when(text.configured()).thenReturn(true);
        when(text.importModel()).thenReturn("stub");
        when(text.importChat(anyString(), anyString(), anyInt(), any(), any())).thenReturn(ANSWER);
        when(columns.mine(7L, "customers")).thenReturn(List.of(new ColumnDef("c1", "Route", "text", null, false, null)));
        when(columns.mine(7L, "suppliers")).thenReturn(List.of(new ColumnDef("c1", "Credit days", "number", null, false, null)));
        VisionDocuments texts = new VisionDocuments(model, reads, usage, 12000, 5, text, 100, 4, 16000, 5000);
        texts.setColumns(columns);
        for (ImportTarget target : List.of(ImportTarget.PRODUCTS, ImportTarget.CUSTOMERS, ImportTarget.SUPPLIERS,
                ImportTarget.PURCHASE_LINES)) {
            RawDocument csv = new RawDocument("f.csv", "sha-fit-" + target, RawDocument.Format.CSV, RawDocument.Kind.TEXT, 1,
                    List.of(RawTable.of("f.csv", List.of(List.of("Name", "Batch", "Qty", "Rate"),
                            List.of("CERELAC STG1 WHEAT APPLE 300G", "4521KX", "48", "172.50")))),
                    "", List.of(), List.of());
            texts.readText(csv, target, 7L);
            texts.readText(csv, target, 8L);
            RawDocument pic = new RawDocument("p.jpg", "sha-fit-pic-" + target, RawDocument.Format.JPEG, RawDocument.Kind.IMAGE, 1,
                    List.of(), "", photo().images(), List.of());
            texts.read(pic, target, 7L);
        }
        assertThat(kept).isNotEmpty().allSatisfy(r -> assertThat(r.getPromptVersion()).hasSizeLessThanOrEqualTo(40));
        // With own columns, another version than the firm with none (whose read is kept apart).
        assertThat(kept.stream().filter(r -> r.getShopId() == 7L).map(AiRead::getPromptVersion))
                .noneMatch(v -> kept.stream().anyMatch(o -> o.getShopId() == 8L && o.getPromptVersion().equals(v)));
    }

    @Test
    void aProductsFileIsAskedForProductsColumns_otherReadsNever() {
        // A Products list file fills the Products columns as a bill does (owner, 22 Nov 2026: Bulk Import).
        assertThat(vision.ownColumnsNote(ImportTarget.PRODUCTS, 7L)).contains("\"Batch no.\" (text)");
        assertThat(vision.ownColumnsNote(ImportTarget.SALE_LINES, 7L)).isEmpty();
        assertThat(vision.ownColumnsNote(ImportTarget.DUES, 7L)).as("firm 7 has no Customers columns").isEmpty();
        assertThat(vision.ownColumnsNote(ImportTarget.PURCHASE_LINES, 8L)).isEmpty();
        assertThat(VisionDocuments.ownPage(ImportTarget.CUSTOMERS)).isEqualTo("customers");
        assertThat(VisionDocuments.ownPage(ImportTarget.SUPPLIERS)).isEqualTo("suppliers");
        assertThat(VisionDocuments.ownPage(ImportTarget.DUES)).isEqualTo("customers");
    }

    /**
     * Import Dues' PDF, Excel or CSV file (owner, 22 Nov 2026): asked for the firm's own Customers columns, as
     * its photos are, with the "own" list in the schema; a firm with none is asked nothing more and sent the
     * schema as before, and its Products columns are never asked for with dues.
     */
    @Test
    void aDuesFileIsAskedForCustomersColumns_onlyWhenTheFirmHasThem() throws Exception {
        TextModel text = mock(TextModel.class);
        when(text.configured()).thenReturn(true);
        when(text.importModel()).thenReturn("stub");
        List<String> sent = new ArrayList<>();
        List<AnswerSchema> schemas = new ArrayList<>();
        when(text.importChat(anyString(), anyString(), anyInt(), any(), any())).thenAnswer(inv -> {
            sent.add(inv.getArgument(1));
            schemas.add(inv.getArgument(4));
            return """
                    {"doc_kind": "other", "headings_seen": ["Customer", "Amount", "Route"], "rows": [
                      {"name": "Sharma Kirana Store", "amount": 5000, "text": "Sharma Kirana Store 5000 North-2",
                       "own": [{"column": "Route", "value": "North-2"}]}]}""";
        });
        when(columns.mine(7L, "customers")).thenReturn(List.of(new ColumnDef("c1", "Route", "text", null, false, null)));
        VisionDocuments texts = new VisionDocuments(mock(VisionModel.class), reads, usage, 12000, 5, text, 100, 4, 16000, 5000);
        texts.setColumns(columns);
        RawDocument csv = new RawDocument("dues.csv", "sha-own-dues", RawDocument.Format.CSV, RawDocument.Kind.TEXT, 1,
                List.of(RawTable.of("dues.csv", List.of(List.of("Customer", "Amount", "Route"),
                        List.of("Sharma Kirana Store", "5000", "North-2")))),
                "", List.of(), List.of());

        VisionRead withColumns = texts.readText(csv, ImportTarget.DUES, 7L);
        texts.readText(csv, ImportTarget.DUES, 8L);

        assertThat(sent).hasSize(2);
        assertThat(sent.get(0)).contains("\"Route\" (text)").contains("each customer").doesNotContain("Batch no.");
        assertThat(schemaText(schemas.get(0))).contains("\"own\"");
        assertThat(withColumns.own().get(0)).containsEntry("Route", "North-2");
        assertThat(sent.get(1)).doesNotContain("\"Route\" (text)").doesNotContain("own columns");
        assertThat(schemaText(schemas.get(1))).doesNotContain("\"own\"");
    }
}
