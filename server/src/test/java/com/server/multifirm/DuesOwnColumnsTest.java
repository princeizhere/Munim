package com.server.multifirm;

import com.server.model.Customer;
import com.server.service.BillImageParserService;
import com.server.service.DuesPhotoReader;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.JsonNode;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

/**
 * Import Dues' photos fill the firm's own Customers columns (owner, 22 Nov 2026): the model is asked for
 * them by name and kind (a stand-in here, never real AI: the same call for either provider), the review
 * gets what's written for each line by column key, and saving puts each value that fits its column on the
 * customer (a later line's wins), keeps a column no line has, drops one that doesn't fit, records the change
 * in the customer's history, and never uses another firm's columns.
 */
class DuesOwnColumnsTest extends VerifyFixtures {

    @Autowired private DuesPhotoReader reader;
    private final BillImageParserService vision = Mockito.mock(BillImageParserService.class);
    private Object realVision;
    private Customer sharma, gupta;

    @BeforeEach
    void customers() {
        realVision = ReflectionTestUtils.getField(reader, "vision");
        ReflectionTestUtils.setField(reader, "vision", vision);
        when(vision.configured()).thenReturn(true);
        sharma = customers.save(Customer.builder().name("Sharma Kirana Store").phone("9876500001").shop(firmA).build());
        gupta = customers.save(Customer.builder().name("Gupta General Store").shop(firmA).build());
    }

    @AfterEach
    void realVision() {
        ReflectionTestUtils.setField(reader, "vision", realVision);
    }

    private static Map<String, Object> line(String name, String mobile, String ref, long amount, Map<?, ?>... own) {
        Map<String, Object> m = new HashMap<>();
        m.put("name", name);
        m.put("name_english", name);
        m.put("mobile", mobile);
        m.put("reference", ref);
        m.put("date", null);
        m.put("date_text", null);
        m.put("amount", amount);
        m.put("readable", true);
        m.put("text", name + " " + amount);
        m.put("own", List.of(own));
        return m;
    }

    private static Map<String, String> own(String column, String value) {
        return Map.of("column", column, "value", value);
    }

    private JsonNode readPhoto(String answer) throws Exception {
        when(vision.read(any(), anyString(), anyString(), anyString(), anyInt(), any())).thenReturn(answer);
        MvcResult r = mvc.perform(multipart("/api/v1/customers/opening-dues/read")
                .file(new MockMultipartFile("photos", "khata.jpg", "image/jpeg", new byte[]{(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, 1, 2, 3}))
                .cookie(cookie(owner)).header("X-Shop-Id", firmA.getId())).andReturn();
        assertStatus(r, 200);
        return body(r);
    }

    /** What the model was told with the photo. */
    private String instruction() throws Exception {
        ArgumentCaptor<String> said = ArgumentCaptor.forClass(String.class);
        verify(vision).read(any(), anyString(), anyString(), said.capture(), anyInt(), any());
        return said.getValue();
    }

    private static Map<String, Object> due(long customerId, String written, long amount, Map<String, String> own) {
        Map<String, Object> m = new HashMap<>();
        m.put("customerId", customerId);
        m.put("writtenRef", written);
        m.put("billDate", null);
        m.put("amount", amount);
        m.put("source", "PHOTO");
        if (own != null) m.put("own", own);
        return m;
    }

    private Map<String, String> extra(long customerId) throws Exception {
        String s = jdbc.queryForObject("SELECT extra FROM customers WHERE id = ?", String.class, customerId);
        return s == null ? Map.of() : json.readValue(s, new TypeReference<Map<String, String>>() {});
    }

    /** The firm's history entries for {@code action} on record {@code id}: each one's changes, field → "from → to". */
    private List<Map<String, String>> history(long shopId, String action, long id) throws Exception {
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
    void ownColumnsAreAskedFor_readByKey_andSavedAsTheRulesSay() throws Exception {
        assertStatus(call(owner, firmA, put("/api/v1/columns/customers"), List.of(
                Map.of("name", "Route", "kind", "text"),
                Map.of("name", "Credit days", "kind", "number"),
                Map.of("name", "Since", "kind", "date"),
                Map.of("name", "Grade", "kind", "choice", "choices", List.of("A", "B")))), 200);
        jdbc.update("UPDATE customers SET extra = ? WHERE id = ?", "{\"c1\":\"Old route\",\"c3\":\"2020-01-01\"}", sharma.getId());

        JsonNode read = readPhoto(json.writeValueAsString(List.of(
                line("Sharma Kirana Store", "9876500001", "41", 5000,
                        own("route", "North-2"), own("Credit days", "thirty"), own("Area", "Ward 5")),
                line("Gupta General Store", null, "42", 3000, own("Credit days", "30"), own("Grade", "b")))));

        // Asked by name and kind, with the choices; only what's written, never guessed.
        String said = instruction();
        assertThat(said).contains("\"Route\" (text)", "\"Credit days\" (a number)", "\"Since\" (a date)",
                "\"Grade\" (a choice: one of A / B)", "never guess");

        // The review: by column key, each value as its column keeps it; one that doesn't fit, or a name that
        // isn't one of the firm's columns, is left out.
        JsonNode lines = read.path("lines");
        assertThat(lines).hasSize(2);
        assertThat(lines.get(0).path("customerId").asLong()).isEqualTo(sharma.getId());
        assertThat(json.convertValue(lines.get(0).path("own"), new TypeReference<Map<String, String>>() {}))
                .containsExactly(Map.entry("c1", "North-2"));
        assertThat(json.convertValue(lines.get(1).path("own"), new TypeReference<Map<String, String>>() {}))
                .containsOnly(Map.entry("c2", "30"), Map.entry("c4", "B"));

        // Saving: a later line's value wins, a value that doesn't fit is dropped, a column no line has keeps
        // the customer's own; a key that isn't one of the firm's columns is ignored.
        MvcResult saved = call(owner, firmA, post("/api/v1/customers/opening-dues"), Map.of("lines", List.of(
                due(sharma.getId(), "41", 5000, Map.of("c1", "North-2", "c2", "thirty")),
                due(gupta.getId(), "42", 3000, Map.of("c2", "30", "c4", "B", "c9", "nope")),
                due(sharma.getId(), "43", 1000, Map.of("c1", "North-3", "c4", "Z")))));
        assertStatus(saved, 201);
        assertThat(extra(sharma.getId())).containsOnly(Map.entry("c1", "North-3"), Map.entry("c3", "2020-01-01"));
        assertThat(extra(gupta.getId())).containsOnly(Map.entry("c2", "30"), Map.entry("c4", "B"));

        // In each customer's history, as any other edit.
        assertThat(history(firmA.getId(), "CUSTOMER_EDITED", sharma.getId()))
                .containsExactly(Map.of("Route", "Old route → North-3"));
        assertThat(history(firmA.getId(), "CUSTOMER_EDITED", gupta.getId()))
                .containsExactly(Map.of("Credit days", " → 30", "Grade", " → B"));

        // The same bills again: nothing new is added, and the same values change nothing.
        assertStatus(call(owner, firmA, post("/api/v1/customers/opening-dues"), Map.of("lines", List.of(
                due(sharma.getId(), "43", 1000, Map.of("c1", "North-3"))))), 201);
        assertThat(history(firmA.getId(), "CUSTOMER_EDITED", sharma.getId())).hasSize(1);

        // A line with no values keeps every column.
        assertStatus(call(owner, firmA, post("/api/v1/customers/opening-dues"), Map.of("lines", List.of(
                due(sharma.getId(), "44", 700, null)))), 201);
        assertThat(extra(sharma.getId())).containsOnly(Map.entry("c1", "North-3"), Map.entry("c3", "2020-01-01"));
    }

    @Test
    void anotherFirmsColumnsAreNeverAskedForReadOrSaved() throws Exception {
        // Firm B has a Route column; firm A has none of its own.
        assertStatus(call(owner, firmB, put("/api/v1/columns/customers"), List.of(Map.of("name", "Route", "kind", "text"))), 200);

        JsonNode read = readPhoto(json.writeValueAsString(List.of(
                line("Sharma Kirana Store", "9876500001", "51", 2000, own("Route", "North-2")))));
        assertThat(instruction()).doesNotContain("Route").doesNotContain("own columns");
        assertThat(read.path("lines").get(0).path("own").isEmpty()).isTrue();

        assertStatus(call(owner, firmA, post("/api/v1/customers/opening-dues"), Map.of("lines", List.of(
                due(sharma.getId(), "51", 2000, Map.of("c1", "North-2"))))), 201);
        assertThat(extra(sharma.getId())).isEmpty();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM audit_log WHERE action = 'CUSTOMER_EDITED' AND entity_id = ?",
                Integer.class, sharma.getId())).isZero();
    }
}
