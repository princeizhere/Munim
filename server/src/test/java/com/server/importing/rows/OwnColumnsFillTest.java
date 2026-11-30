package com.server.importing.rows;

import com.server.dto.columns.ColumnDef;
import com.server.importing.ImportRow;
import com.server.service.UniversalImportService;
import com.server.service.FirmColumnsService;
import org.junit.jupiter.api.Test;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Own columns filled from a bill or a file (owner, 22 Nov 2026): what the bill has is set (the latest
 * bill updates it), what it hasn't got keeps the record's own, a value that doesn't fit its kind is
 * dropped, and a key that isn't one of the page's own columns is never used.
 */
class OwnColumnsFillTest {

    private final ObjectMapper mapper = JsonMapper.builder().build();
    private final FirmColumnsService columns = new FirmColumnsService(null, null, mapper, null);

    private final List<ColumnDef> mine = List.of(
            new ColumnDef("c1", "Batch no.", "text", null, false, null),
            new ColumnDef("c2", "Expiry", "date", null, false, null),
            new ColumnDef("c3", "Box qty", "number", null, false, null),
            new ColumnDef("c4", "Cold", "yesno", null, false, null),
            new ColumnDef("c5", "Grade", "choice", List.of("A", "B"), false, null));

    private Map<String, String> fill(String existing, Map<String, String> read) {
        return columns.values(columns.fill(mine, existing, read));
    }

    @Test
    void theBillsValuesAreSetAndTheLatestBillUpdates() {
        String had = columns.json(Map.of("c1", "OLD", "c2", "2026-12-31"));
        assertThat(fill(had, Map.of("c1", "4521KX", "c3", "1,200", "c4", "haan", "c5", "b")))
                .containsEntry("c1", "4521KX").containsEntry("c2", "2026-12-31")
                .containsEntry("c3", "1200").containsEntry("c4", "yes").containsEntry("c5", "B");
        assertThat(fill(null, Map.of("c2", "Exp 08/27"))).containsExactlyEntriesOf(Map.of("c2", "2027-08-31"));
    }

    @Test
    void emptyWrongOrForeignValuesNeverWipeOrAdd() {
        String had = columns.json(Map.of("c1", "OLD", "c2", "2026-12-31", "c3", "5"));
        assertThat(fill(had, Map.of("c1", "   ", "c2", "soon", "c3", "a dozen", "c4", "maybe", "c5", "Z", "c9", "x")))
                .containsExactlyInAnyOrderEntriesOf(Map.of("c1", "OLD", "c2", "2026-12-31", "c3", "5"));
        assertThat(columns.fill(mine, had, Map.of())).isEqualTo(had);
        assertThat(columns.fill(mine, had, null)).isEqualTo(had);
        assertThat(columns.fill(List.of(), had, Map.of("c1", "NEW"))).isEqualTo(had);
    }

    @Test
    void valuesNamedByColumnNameMatchInAnyCapitalsAndSpaces_andOnlyTheFirmsOwn() {
        assertThat(FirmColumnsService.byName(mine, Map.of("batch  NO.", "4521KX", " EXPIRY", "08/27", "Rack", "B-4",
                "Box qty", "a dozen")))
                .containsExactlyInAnyOrderEntriesOf(Map.of("c1", "4521KX", "c2", "2027-08-31"));
        assertThat(FirmColumnsService.byName(mine, null)).isEmpty();
        assertThat(FirmColumnsService.byName(List.of(), Map.of("Batch no.", "X"))).isEmpty();
    }

    @Test
    void aBillsLinesGetTheirOwnColumnsValuesByKey_forTheReviewToShow() {
        ImportRow cerelac = new ImportRow(0, 1, ImportRow.Status.OK, Map.of("name", "Cerelac 1"), List.of(), List.of(), null);
        ImportRow maggi = new ImportRow(1, 1, ImportRow.Status.CHECK, Map.of("name", "Maggi"), List.of(), List.of("check"), null);
        List<ImportRow> out = UniversalImportService.withOwnColumns(List.of(cerelac, maggi),
                Map.of(0, Map.of("BATCH NO.", "4521KX", "Expiry", "not printed?", "Rack", "B-4")), mine);

        assertThat(out.get(0).values()).containsEntry("name", "Cerelac 1")
                .containsEntry("extra", Map.of("c1", "4521KX"));
        assertThat(out.get(1)).isSameAs(maggi);
        // A firm with no columns of its own: the lines as they were.
        List<ImportRow> none = List.of(cerelac);
        assertThat(UniversalImportService.withOwnColumns(none, Map.of(0, Map.of("Batch no.", "X")), List.of())).isSameAs(none);
    }

    @Test
    void anOldSavedTakeFromEachBillFieldIsStillRead() {
        String old = "[{\"key\":\"c1\",\"name\":\"Batch no.\",\"kind\":\"text\",\"choices\":null,\"hidden\":false,"
                + "\"fromBill\":true,\"builtIn\":null}]";
        List<ColumnDef> read = mapper.readValue(old, new TypeReference<List<ColumnDef>>() {});
        assertThat(read).containsExactly(new ColumnDef("c1", "Batch no.", "text", null, false, null));
    }
}
