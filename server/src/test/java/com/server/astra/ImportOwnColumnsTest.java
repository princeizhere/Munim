package com.server.astra;

import com.server.importing.ImportRow;
import com.server.service.UniversalImportService;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.JsonNode;

import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

/**
 * A list page's Bulk Import fills the firm's own columns (owner, 22 Nov 2026): a file column whose heading is
 * an own column's name (any capitals, spaces or punctuation) fills it, shown in the review first; saving sets
 * what the file has (new and existing records, the latest file wins), keeps what it hasn't got, drops a value
 * that doesn't fit its column, and never uses another firm's columns.
 */
class ImportOwnColumnsTest extends AstraTestBase {

    private Map<String, String> extra(String table, long id) throws Exception {
        String s = jdbc.queryForObject("SELECT extra FROM " + table + " WHERE id = ?", String.class, id);
        if (s == null) return Map.of();
        return json.readValue(s, new TypeReference<Map<String, String>>() {});
    }

    private long idOf(String table, long shopId, String name) {
        return jdbc.queryForObject("SELECT id FROM " + table + " WHERE shop_id = ? AND lower(name) = lower(?) ORDER BY id DESC LIMIT 1",
                Long.class, shopId, name);
    }

    @Test
    void aProductsFilesOwnColumnsAreShownInTheReviewAndSavedOnNewAndExistingProducts() throws Exception {
        assertStatus(call(owner, firmA, put("/api/v1/columns/products"), List.of(
                Map.of("name", "Batch no.", "kind", "text"),
                Map.of("name", "Expiry", "kind", "date"))), 200);
        long cerelac = product(firmA, "Cerelac 1", 100, 0, Map.of("mrp", 121,
                "extra", Map.of("c1", "OLD-1", "c2", "2026-12-31")));
        String csv = "Name,MRP,Sale Price,BATCH NO,expiry\n"
                + "Cerelac 1,121,100,4521KX,\n"
                + "Lactogen 2,250,230,N-77,08/27\n"
                + "Maggi,14,12,,soon\n";
        byte[] bytes = csv.getBytes(StandardCharsets.UTF_8);

        // The review shows what the file has, by column key.
        MvcResult read = upload(owner, firmA, "/api/v1/imports/read?target=PRODUCTS", "items.csv", "text/csv", bytes);
        assertStatus(read, 200);
        Map<String, JsonNode> byName = new HashMap<>();
        for (JsonNode row : body(read).path("preview").path("rows")) byName.put(row.path("values").path("name").asString(), row);
        if (byName.isEmpty()) for (JsonNode row : body(read).path("rows")) byName.put(row.path("values").path("name").asString(), row);
        assertThat(byName.get("Lactogen 2").path("values").path("extra").path("c1").asString()).isEqualTo("N-77");
        assertThat(byName.get("Lactogen 2").path("values").path("extra").path("c2").asString()).isEqualTo("2027-08-31");
        assertThat(byName.get("Maggi").path("values").path("extra").isMissingNode()).as("'soon' isn't a date").isTrue();

        assertStatus(listImport(owner, firmA, "PRODUCTS", "items.csv", "text/csv", bytes), 201);
        assertThat(extra("products", cerelac)).as("the file's batch replaces the old; the expiry it hasn't got stays")
                .containsEntry("c1", "4521KX").containsEntry("c2", "2026-12-31");
        assertThat(extra("products", idOf("products", firmA.getId(), "Lactogen 2")))
                .containsExactlyInAnyOrderEntriesOf(Map.of("c1", "N-77", "c2", "2027-08-31"));
        assertThat(extra("products", idOf("products", firmA.getId(), "Maggi"))).as("a value that doesn't fit is dropped").isEmpty();
    }

    /** The firm's history entries for {@code action} on record {@code id}: each one's changes, field → "from → to". */
    static List<Map<String, String>> history(org.springframework.jdbc.core.JdbcTemplate jdbc, tools.jackson.databind.ObjectMapper json,
                                             long shopId, String action, long id) throws Exception {
        List<Map<String, String>> out = new java.util.ArrayList<>();
        for (Map<String, Object> row : jdbc.queryForList("SELECT changes FROM audit_log WHERE shop_id = ? AND action = ?"
                + " AND entity_id = ? ORDER BY id", shopId, action, id)) {
            Map<String, String> changes = new java.util.LinkedHashMap<>();
            Object raw = row.get("changes");
            if (raw != null) for (JsonNode c : json.readTree(raw.toString())) {
                changes.put(c.path("field").asString(), (c.path("from").isNull() ? "" : c.path("from").asString())
                        + " → " + (c.path("to").isNull() ? "" : c.path("to").asString()));
            }
            out.add(changes);
        }
        return out;
    }

    @Test
    void anImportsChangesToOwnColumnsAreInEachRecordsHistory() throws Exception {
        assertStatus(call(owner, firmA, put("/api/v1/columns/products"), List.of(
                Map.of("name", "Batch no.", "kind", "text"),
                Map.of("name", "Expiry", "kind", "date"))), 200);
        assertStatus(call(owner, firmA, put("/api/v1/columns/customers"), List.of(Map.of("name", "Route", "kind", "text"))), 200);
        long cerelac = product(firmA, "Cerelac 1", 100, 0, Map.of("mrp", 121,
                "extra", Map.of("c1", "OLD-1", "c2", "2026-12-31")));
        long maggi = product(firmA, "Maggi", 12, 0, Map.of("mrp", 14, "extra", Map.of("c1", "M-1")));
        String csv = "Name,MRP,Sale Price,Batch no.,Expiry\n"
                + "Cerelac 1,121,100,4521KX,\n"
                + "Maggi,14,12,M-1,\n"
                + "Lactogen 2,250,230,N-77,08/27\n";
        assertStatus(listImport(owner, firmA, "PRODUCTS", "items.csv", "text/csv", csv.getBytes(StandardCharsets.UTF_8)), 201);

        long shop = firmA.getId();
        assertThat(history(jdbc, json, shop, "PRODUCT_EDITED", cerelac)).as("the batch the file changed, by the column's name")
                .containsExactly(Map.of("Batch no.", "OLD-1 → 4521KX"));
        assertThat(history(jdbc, json, shop, "PRODUCT_EDITED", maggi)).as("the same batch again changes nothing").isEmpty();
        long lactogen = idOf("products", shop, "Lactogen 2");
        assertThat(history(jdbc, json, shop, "PRODUCT_EDITED", lactogen)).as("a product the file added has its 'added' entry only")
                .isEmpty();

        com.server.model.Customer c = newCustomer(firmA, "Ramesh Kirana");
        long ramesh = c.getId();
        String customers = "Name,Mobile,Route\n" + c.getName() + ",9876500031,North-2\nSharma Stores,9876500032,South-1\n";
        assertStatus(listImport(owner, firmA, "CUSTOMERS", "customers.csv", "text/csv", customers.getBytes(StandardCharsets.UTF_8)), 201);
        assertThat(extra("customers", ramesh)).containsEntry("c1", "North-2");
        assertThat(history(jdbc, json, shop, "CUSTOMER_EDITED", ramesh)).containsExactly(Map.of("Route", " → North-2"));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM audit_log WHERE shop_id = ? AND action LIKE '%_EDITED'"
                + " AND changes LIKE '%Batch%'", Integer.class, firmB.getId())).as("never in another firm's history").isZero();
    }

    @Test
    void anotherFirmsColumnsAreNeverUsed() throws Exception {
        assertStatus(call(owner, firmA, put("/api/v1/columns/products"), List.of(Map.of("name", "Batch no.", "kind", "text"))), 200);
        assertStatus(call(owner, firmB, put("/api/v1/columns/products"), List.of(Map.of("name", "Rack", "kind", "text"))), 200);
        String csv = "Name,MRP,Sale Price,Batch no.\nKit Kat,10,9,B-1\n";
        assertStatus(listImport(owner, firmB, "PRODUCTS", "items.csv", "text/csv", csv.getBytes(StandardCharsets.UTF_8)), 201);
        assertThat(extra("products", idOf("products", firmB.getId(), "Kit Kat"))).as("firm B has no Batch no. column").isEmpty();
    }

    @Test
    void aCustomersAndASuppliersFileFillTheirOwnColumns() throws Exception {
        assertStatus(call(owner, firmA, put("/api/v1/columns/customers"), List.of(Map.of("name", "Route", "kind", "text"))), 200);
        assertStatus(call(owner, firmA, put("/api/v1/columns/suppliers"), List.of(Map.of("name", "Credit days", "kind", "number"))), 200);
        String customers = "Name,Mobile,Route\nRamesh Kirana,9876500011,North-2\n";
        assertStatus(listImport(owner, firmA, "CUSTOMERS", "customers.csv", "text/csv", customers.getBytes(StandardCharsets.UTF_8)), 201);
        assertThat(extra("customers", idOf("customers", firmA.getId(), "Ramesh Kirana"))).containsEntry("c1", "North-2");

        String suppliers = "Name,Mobile,Credit Days\nNestle Agency,9876500022,30\n";
        assertStatus(listImport(owner, firmA, "SUPPLIERS", "suppliers.csv", "text/csv", suppliers.getBytes(StandardCharsets.UTF_8)), 201);
        assertThat(extra("suppliers", idOf("suppliers", firmA.getId(), "Nestle Agency"))).containsEntry("c1", "30");
    }

    @Test
    void anOwnColumnTypedInTheCustomersReviewIsWhatIsSaved() throws Exception {
        assertStatus(call(owner, firmA, put("/api/v1/columns/customers"), List.of(Map.of("name", "Route", "kind", "text"))), 200);
        String csv = "Name,Mobile,Route\nRamesh Kirana,9876500041,North-2\nSharma Stores,9876500042,South-1\n";
        MvcResult read = upload(owner, firmA, "/api/v1/imports/read?target=CUSTOMERS", "customers.csv", "text/csv",
                csv.getBytes(StandardCharsets.UTF_8));
        assertStatus(read, 200);
        JsonNode rows = body(read).path("preview").path("rows");
        if (rows.isMissingNode() || rows.isEmpty()) rows = body(read).path("rows");
        int sharma = -1;
        for (JsonNode row : rows) if ("Sharma Stores".equals(row.path("values").path("name").asString())) sharma = row.path("row").asInt();
        assertThat(sharma).isGreaterThanOrEqualTo(0);
        String id = body(read).path("uploadId").asString();
        // The review sends a row whose own column was typed with that column only (own.c1): the rest as read.
        assertStatus(call(owner, firmA, org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/api/v1/imports/" + id + "/start"),
                Map.of("fixedRows", List.of(Map.of("row", sharma, "values", Map.of("own.c1", "East-9"))))), 201);
        long s = idOf("customers", firmA.getId(), "Sharma Stores");
        assertThat(extra("customers", s)).as("the typed Route, not the file's").containsEntry("c1", "East-9");
        assertThat(jdbc.queryForObject("SELECT phone FROM customers WHERE id = ?", String.class, s)).as("the rest as read")
                .contains("9876500042");
        assertThat(extra("customers", idOf("customers", firmA.getId(), "Ramesh Kirana"))).containsEntry("c1", "North-2");
    }

    @Test
    void aRowFixedInTheReviewKeepsItsOwnValues_withThoseTypedOverThem() {
        ImportRow fixed = new ImportRow(3, 1, ImportRow.Status.OK, Map.of("name", "Maggi"), List.of(), List.of(), null);
        ImportRow out = UniversalImportService.withTypedOwn(fixed, Map.of("c1", "B-1", "c2", "2027-01-31"),
                Map.of("own.c1", "B-2", "own.c2", " ", "own.c3", "X", "name", "Maggi"));
        assertThat(out.values()).containsEntry("name", "Maggi").containsEntry("extra", Map.of("c1", "B-2", "c3", "X"));
        assertThat(UniversalImportService.withTypedOwn(fixed, null, Map.of("name", "Maggi"))).isSameAs(fixed);
    }
}
