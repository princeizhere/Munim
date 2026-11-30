package com.server.multifirm;

import com.server.model.Customer;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.JsonNode;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

/**
 * Import Dues' PDF, Excel and CSV files fill the firm's own Customers columns as its photos do (owner, 22 Nov
 * 2026): a file column whose heading is an own column's name (any capitals, spaces or punctuation) is read for
 * each line (the AI's stand-in here, StubTextVision: never real AI), the review gets each line's values by
 * column key, and saving puts each value that fits on the customer, keeps a column the file hasn't got, drops
 * one that doesn't fit, records the change in the customer's history, and never uses another firm's columns.
 */
class DuesFileOwnColumnsTest extends VerifyFixtures {

    private Customer sharma, gupta;

    @BeforeEach
    void customers() {
        sharma = customers.save(Customer.builder().name("Sharma Kirana Store").phone("9876500001").shop(firmA).build());
        gupta = customers.save(Customer.builder().name("Gupta General Store").shop(firmA).build());
    }

    private JsonNode readFile(com.server.model.Shop firm, String name, String type, byte[] bytes) throws Exception {
        MvcResult r = mvc.perform(multipart("/api/v1/customers/opening-dues/read")
                .file(new MockMultipartFile("photos", name, type, bytes))
                .cookie(cookie(owner)).header("X-Shop-Id", firm.getId())).andReturn();
        assertStatus(r, 200);
        JsonNode body = body(r);
        assertThat(body.path("photos").get(0).path("error").isNull()).as(body.toString()).isTrue();
        return body;
    }

    private Map<String, String> ownOf(JsonNode line) {
        return json.convertValue(line.path("own"), new TypeReference<Map<String, String>>() {});
    }

    private static Map<String, Object> due(long customerId, String written, long amount, Map<String, String> own) {
        Map<String, Object> m = new HashMap<>();
        m.put("customerId", customerId);
        m.put("writtenRef", written);
        m.put("billDate", null);
        m.put("amount", amount);
        m.put("source", "TYPED");
        if (own != null && !own.isEmpty()) m.put("own", own);
        return m;
    }

    private Map<String, String> extra(long customerId) throws Exception {
        String s = jdbc.queryForObject("SELECT extra FROM customers WHERE id = ?", String.class, customerId);
        return s == null ? Map.of() : json.readValue(s, new TypeReference<Map<String, String>>() {});
    }

    private List<Map<String, String>> history(long shopId, long id) throws Exception {
        List<Map<String, String>> out = new java.util.ArrayList<>();
        for (Map<String, Object> row : jdbc.queryForList("SELECT changes FROM audit_log WHERE shop_id = ? AND action = 'CUSTOMER_EDITED'"
                + " AND entity_id = ? ORDER BY id", shopId, id)) {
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

    private void firmAColumns() throws Exception {
        assertStatus(call(owner, firmA, put("/api/v1/columns/customers"), List.of(
                Map.of("name", "Route", "kind", "text"),
                Map.of("name", "Credit days", "kind", "number"),
                Map.of("name", "Since", "kind", "date"))), 200);
    }

    @Test
    void aDuesCsvsOwnColumnsAreShownInTheReview_andSavedAsTheRulesSay() throws Exception {
        firmAColumns();
        jdbc.update("UPDATE customers SET extra = ? WHERE id = ?", "{\"c1\":\"Old route\",\"c3\":\"2020-01-01\"}", sharma.getId());

        // Headings in any capitals and punctuation; "thirty" isn't a number; there's no Since column in the file.
        String csv = "Customer,Mobile,Bill no.,Amount due,ROUTE,credit-days\n"
                + "Sharma Kirana Store,9876500001,41,5000,North-2,thirty\n"
                + "Gupta General Store,,42,3000,,30\n";
        JsonNode lines = readFile(firmA, "dues.csv", "text/csv", csv.getBytes(StandardCharsets.UTF_8)).path("lines");

        assertThat(lines).hasSize(2);
        assertThat(lines.get(0).path("customerId").asLong()).isEqualTo(sharma.getId());
        assertThat(ownOf(lines.get(0))).as("'thirty' doesn't fit a number").containsExactly(Map.entry("c1", "North-2"));
        assertThat(lines.get(1).path("customerId").asLong()).isEqualTo(gupta.getId());
        assertThat(ownOf(lines.get(1))).as("an empty cell stays out").containsExactly(Map.entry("c2", "30"));

        // Saved as the review sends it (a value typed that doesn't fit is dropped there too).
        Map<String, String> sharmaOwn = new HashMap<>(ownOf(lines.get(0)));
        sharmaOwn.put("c2", "thirty");
        assertStatus(call(owner, firmA, post("/api/v1/customers/opening-dues"), Map.of("lines", List.of(
                due(sharma.getId(), "41", 5000, sharmaOwn),
                due(gupta.getId(), "42", 3000, ownOf(lines.get(1)))))), 201);
        assertThat(extra(sharma.getId())).as("the file's Route; the Since it hasn't got stays")
                .containsOnly(Map.entry("c1", "North-2"), Map.entry("c3", "2020-01-01"));
        assertThat(extra(gupta.getId())).containsOnly(Map.entry("c2", "30"));
        assertThat(history(firmA.getId(), sharma.getId())).containsExactly(Map.of("Route", "Old route → North-2"));
        assertThat(history(firmA.getId(), gupta.getId())).containsExactly(Map.of("Credit days", " → 30"));
    }

    /** The import's own Dues target (read, then start) shows and saves them too. */
    @Test
    void aDuesFileImportedThroughTheImportSavesItsOwnColumns() throws Exception {
        firmAColumns();
        jdbc.update("UPDATE customers SET extra = ? WHERE id = ?", "{\"c3\":\"2020-01-01\"}", sharma.getId());
        String csv = "Customer,Mobile,Bill no.,Amount due,Route,Credit days\n"
                + "Sharma Kirana Store,9876500001,71,1200,East-4,soon\n";
        MvcResult r = mvc.perform(multipart("/api/v1/imports/read")
                .file(new MockMultipartFile("file", "dues.csv", "application/octet-stream", csv.getBytes(StandardCharsets.UTF_8)))
                .param("target", "DUES")
                .cookie(cookie(owner)).header("X-Shop-Id", firmA.getId())).andReturn();
        assertStatus(r, 200);
        JsonNode read = body(r);
        JsonNode row = read.path("preview").path("rows").get(0);
        assertThat(row.path("match").path("id").asLong()).isEqualTo(sharma.getId());
        assertThat(json.convertValue(row.path("values").path("extra"), new TypeReference<Map<String, String>>() {}))
                .as("'soon' isn't a number").containsExactly(Map.entry("c1", "East-4"));

        MvcResult started = call(owner, firmA, post("/api/v1/imports/" + read.path("uploadId").asString() + "/start"), Map.of());
        assertStatus(started, 201);
        assertThat(body(started).path("imported").asInt()).isEqualTo(1);
        assertThat(extra(sharma.getId())).containsOnly(Map.entry("c1", "East-4"), Map.entry("c3", "2020-01-01"));
        assertThat(history(firmA.getId(), sharma.getId())).containsExactly(Map.of("Route", " → East-4"));
    }

    @Test
    void aDuesExcelFilesOwnColumnsAreReadTheSame() throws Exception {
        firmAColumns();
        byte[] xlsx;
        try (XSSFWorkbook wb = new XSSFWorkbook(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            Sheet sheet = wb.createSheet("Dues");
            String[][] cells = {
                    {"Customer", "Mobile", "Bill no.", "Amount due", "Route", "Credit Days"},
                    {"Gupta General Store", "", "G-7", "700", "South-1", "45"}};
            for (int i = 0; i < cells.length; i++) {
                Row row = sheet.createRow(i);
                for (int c = 0; c < cells[i].length; c++) row.createCell(c).setCellValue(cells[i][c]);
            }
            wb.write(out);
            xlsx = out.toByteArray();
        }
        JsonNode lines = readFile(firmA, "dues.xlsx", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", xlsx)
                .path("lines");
        assertThat(lines).hasSize(1);
        assertThat(lines.get(0).path("customerId").asLong()).isEqualTo(gupta.getId());
        assertThat(ownOf(lines.get(0))).containsOnly(Map.entry("c1", "South-1"), Map.entry("c2", "45"));
    }

    @Test
    void aDuesFileWithNoColumnOfTheFirmsKeepsEveryValue() throws Exception {
        firmAColumns();
        jdbc.update("UPDATE customers SET extra = ? WHERE id = ?", "{\"c1\":\"Old route\"}", sharma.getId());
        String csv = "Customer,Mobile,Bill no.,Amount due,Area\nSharma Kirana Store,9876500001,61,900,Ward 5\n";
        JsonNode lines = readFile(firmA, "dues.csv", "text/csv", csv.getBytes(StandardCharsets.UTF_8)).path("lines");
        assertThat(ownOf(lines.get(0))).as("Area isn't one of the firm's columns").isEmpty();

        assertStatus(call(owner, firmA, post("/api/v1/customers/opening-dues"), Map.of("lines", List.of(
                due(sharma.getId(), "61", 900, ownOf(lines.get(0)))))), 201);
        assertThat(extra(sharma.getId())).containsOnly(Map.entry("c1", "Old route"));
        assertThat(history(firmA.getId(), sharma.getId())).isEmpty();
    }

    @Test
    void anotherFirmsColumnsAreNeverReadOrSaved() throws Exception {
        // Firm B has a Route column; firm A has none of its own.
        assertStatus(call(owner, firmB, put("/api/v1/columns/customers"), List.of(Map.of("name", "Route", "kind", "text"))), 200);
        String csv = "Customer,Mobile,Bill no.,Amount due,Route\nSharma Kirana Store,9876500001,51,2000,North-2\n";
        JsonNode lines = readFile(firmA, "dues.csv", "text/csv", csv.getBytes(StandardCharsets.UTF_8)).path("lines");
        assertThat(lines.get(0).path("customerId").asLong()).isEqualTo(sharma.getId());
        assertThat(ownOf(lines.get(0))).isEmpty();

        assertStatus(call(owner, firmA, post("/api/v1/customers/opening-dues"), Map.of("lines", List.of(
                due(sharma.getId(), "51", 2000, Map.of("c1", "North-2"))))), 201);
        assertThat(extra(sharma.getId())).isEmpty();
        assertThat(history(firmA.getId(), sharma.getId())).isEmpty();
    }
}
