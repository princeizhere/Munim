package com.server.importing.rows;

import com.server.importing.ImportRow;
import com.server.importing.ImportRow.Status;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * A bill's short names ({@link LineRows#shortNames}): one short name at one MRP is one product, its
 * lines joined whatever the bill calls them (owner, 15 and 22 Nov 2026: "Kit Kat" at 50 is one product).
 */
class LineShortNamesTest {

    /** A line as read: its full name and MRP. */
    private static ImportRow line(int row, String name, String mrp) {
        Map<String, Object> values = new LinkedHashMap<>();
        values.put("name", name);
        values.put("qty", new BigDecimal("10"));
        values.put("mrp", new BigDecimal(mrp).setScale(2));
        return new ImportRow(row, 0, Status.OK, values, List.of(name), List.of(), null);
    }

    private static Object shortName(List<ImportRow> rows, int i) {
        return rows.get(i).values().get("short_name");
    }

    @Test
    void theSameItemRepeatedKeepsItsShortName() {
        List<ImportRow> rows = List.of(
                line(0, "LACTOGEN PRO1 BIB 24x400g INNW", "460"),
                line(1, "LACTOGEN PRO1 BIB 24x400g INNW", "460"));
        Map<Integer, String> suggested = Map.of(0, "Lactogen Pro 1", 1, "Lactogen Pro 1");

        List<ImportRow> out = LineRows.shortNames(rows, suggested);

        assertThat(shortName(out, 0)).isEqualTo("Lactogen Pro 1");
        assertThat(shortName(out, 1)).isEqualTo("Lactogen Pro 1");
    }

    @Test
    void differentFullNamesAtOneMrpShareTheShortName() {
        // Names are trimmed, so two Kit Kat lines at Rs 50 are one "Kit Kat" product, whatever the bill
        // calls them: both get "Kit Kat", and the review and the save join them.
        List<ImportRow> rows = List.of(
                line(0, "KIT KAT 4 FINGER 41.5G", "50"),
                line(1, "KIT KAT DESSERT DELIGHT 50G", "50"));
        Map<Integer, String> suggested = Map.of(0, "Kit Kat", 1, "Kit Kat");

        List<ImportRow> out = LineRows.shortNames(rows, suggested);

        assertThat(shortName(out, 0)).isEqualTo("Kit Kat");
        assertThat(shortName(out, 1)).isEqualTo("Kit Kat");
    }

    @Test
    void oneShortNameAtTwoMrpsIsTwoProductsEachNamedShort() {
        List<ImportRow> rows = List.of(
                line(0, "KIT KAT 2F MINI 24(12x2.1g) IN", "10"),
                line(1, "KIT KAT 2F 24F 18(1+2X22.5g) Festive IN", "50"));
        Map<Integer, String> suggested = Map.of(0, "Kit Kat", 1, "Kit Kat");

        List<ImportRow> out = LineRows.shortNames(rows, suggested);

        assertThat(shortName(out, 0)).isEqualTo("Kit Kat");
        assertThat(shortName(out, 1)).isEqualTo("Kit Kat");
        assertThat(out.get(0).values().get("mrp")).isNotEqualTo(out.get(1).values().get("mrp"));
    }
}
