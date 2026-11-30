package com.server.astra;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;

import java.io.InputStream;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Owner, 22 Nov 2026: a supplier's bill line finds the firm's product by the firm's own names, so
 * "MAGGI MASALA-AE-MAGIC 6G" at MRP 5 is its "Maggi Masala", never its "Maggi" noodles at 5, and
 * "LACTOGEN PRO1" is its "Lactogen 1" (the AI's "Lactogen Pro 1" made a second product). Read as
 * Update Inventory reads a bill (PURCHASE_LINES), on a Nestle distributor's invoice of 16 lines with
 * an MRP column (imports/universal/nestle-ssd-1187.pdf; the AI's answer is stored).
 * <p>
 * Correct: each line's match is the firm's product whose words are all on the line at its MRP, the
 * widest one when several fit, and its short name becomes that product's name; a line two products
 * could be has both as choices and no match; a product covering little of the line is marked to
 * check; a line at an MRP the firm has none of finds none.
 */
class OwnNamesPurchaseReadTest extends R2TestBase {

    private final Map<String, Long> ids = new HashMap<>();

    @BeforeEach
    void theFirmsProducts() throws Exception {
        // As GM Sausar names them (unit, MRP); "Nescafe Jar" and "Everyday" are there for the choice and the check.
        add("Maggi", "BOX", 5);
        add("Maggi Masala", "PC", 5);
        add("Maggi Masala Sachet", "PKT", 5);
        add("Lactogen 1", "PC", 460);
        add("Lactogen 2", "PC", 470);
        add("Kit Kat", "BOX", 10);
        add("Kit Kat", "BOX", 50);
        add("Cerelac 1 Wheat Apple", "PC", 285);
        add("Bar One", "BOX", 10);
        add("Munch", "PC", 5);
        add("Nescafe Classic", "PC", 210);
        add("Nescafe Jar", "PC", 210);
        add("Milkybar", "BOX", 10);
        add("Everyday", "PC", 215);
        add("Milkmaid", "PC", 150);
        // Were the firm to have both at 14: the noodles line's words fit both, and the AI says "Maggi".
        add("Maggi", "PKT", 14);
        add("Maggi Masala", "PKT", 14);
        // For the hard cases' bill (edge-ssd-1190.pdf).
        add("Lux", "PC", 10);
        add("Lifebuoy", "PC", 10);
        add("Pav Bhaji Masala", "PKT", 10);
        add("Pav Bhaji Masala 100g", "PKT", 64);
        add("Nan Pro 1", "PC", 755);
        add("Nan Pro 2", "PC", 755);
    }

    private void add(String name, String unit, int mrp) throws Exception {
        long id = product(firmA, name, Math.round(mrp * 0.9 * 100) / 100.0, 10, Map.of("unit", unit, "mrp", mrp));
        ids.put(name + "@" + mrp, id);
    }

    private static byte[] bill() throws Exception {
        return file("/imports/universal/nestle-ssd-1187.pdf");
    }

    private static byte[] file(String path) throws Exception {
        try (InputStream in = Objects.requireNonNull(OwnNamesPurchaseReadTest.class.getResourceAsStream(path))) {
            return in.readAllBytes();
        }
    }

    private JsonNode rows() throws Exception {
        return read(bill(), 16);
    }

    private JsonNode read(byte[] pdf, int lines) throws Exception {
        MvcResult r = upload(owner, firmA, "/api/v1/imports/read?target=PURCHASE_LINES", "bill.pdf", "application/pdf", pdf);
        assertThat(status(r)).as(r.getResponse().getContentAsString()).isEqualTo(200);
        JsonNode rows = body(r).path("preview").path("rows");
        assertThat(rows.size()).isEqualTo(lines);
        return rows;
    }

    private static boolean unmatched(JsonNode r) {
        return r.path("match").isNull() || r.path("match").isMissingNode();
    }

    private static JsonNode line(JsonNode rows, String name) {
        for (JsonNode r : rows) if (name.equals(r.path("values").path("name").asString())) return r;
        throw new AssertionError("No line " + name);
    }

    private void assertMatched(JsonNode rows, String line, String product, int mrp) {
        JsonNode r = line(rows, line);
        assertThat(r.path("match").path("id").asLong()).as(line).isEqualTo(ids.get(product + "@" + mrp));
        assertThat(r.path("match").path("name").asString()).as(line).isEqualTo(product);
        assertThat(r.path("values").path("short_name").asString()).as(line + ": named as the firm names it").isEqualTo(product);
        assertThat(r.path("values").has("choices")).as(line).isFalse();
        assertThat(r.path("values").path("check_match").asBoolean()).as(line).isFalse();
    }

    @Test
    void masalaAeMagicIsTheFirmsMaggiMasala_notItsNoodles() throws Exception {
        assertMatched(rows(), "MAGGI MASALA-AE-MAGIC 6G 600X", "Maggi Masala", 5);
    }

    @Test
    void eachLineFindsTheFirmsOwnProduct() throws Exception {
        JsonNode rows = rows();
        assertMatched(rows, "LACTOGEN PRO1 BIB 24x400g INNW", "Lactogen 1", 460);
        assertMatched(rows, "LACTOGEN PRO2 BIB 24x400g INNW", "Lactogen 2", 470);
        assertMatched(rows, "KIT KAT 2F MINI 24(12x2.1g) IN", "Kit Kat", 10);
        assertMatched(rows, "KIT KAT 4F 41.5G 24X IN", "Kit Kat", 50);
        assertMatched(rows, "KIT KAT DESSERT DELIGHT 50G 24X", "Kit Kat", 50);
        assertMatched(rows, "CERELAC WHEAT APPLE STG1 300G BIB", "Cerelac 1 Wheat Apple", 285);
        assertMatched(rows, "BAR ONE 10/- 18G 40X", "Bar One", 10);
        assertMatched(rows, "MUNCH 5/- 8.9G 60X", "Munch", 5);
        assertMatched(rows, "MILKYBAR CHOO 10/- 40X", "Milkybar", 10);
        assertMatched(rows, "MILKMAID 400G TIN 48X", "Milkmaid", 150);
    }

    @Test
    void twoProductsThatCouldBeItAreTheOwnersToPick() throws Exception {
        JsonNode r = line(rows(), "NESCAFE CLASSIC JAR 50G");
        assertThat(r.path("match").isNull() || r.path("match").isMissingNode()).isTrue();
        JsonNode choices = r.path("values").path("choices");
        assertThat(choices.size()).isEqualTo(2);
        assertThat(choices.get(0).path("name").asString()).isEqualTo("Nescafe Classic");
        assertThat(choices.get(0).path("id").asLong()).isEqualTo(ids.get("Nescafe Classic@210"));
        assertThat(choices.get(1).path("name").asString()).isEqualTo("Nescafe Jar");
        assertThat(r.path("notes").toString()).contains("Could be Nescafe Classic or Nescafe Jar: pick one");
    }

    @Test
    void theAiNamingAnotherProductThatFitsIsTheOwnersToPick() throws Exception {
        // "MAGGI 2MIN MASALA 70G" at 14: its words make it "Maggi Masala", the AI's short name "Maggi"
        // (the noodles). They disagree, so neither is taken.
        JsonNode r = line(rows(), "MAGGI 2MIN MASALA 70G 96X IN");
        assertThat(r.path("match").isNull() || r.path("match").isMissingNode()).isTrue();
        JsonNode choices = r.path("values").path("choices");
        assertThat(choices.size()).isEqualTo(2);
        assertThat(choices.get(0).path("id").asLong()).isEqualTo(ids.get("Maggi@14"));
        assertThat(choices.get(1).path("id").asLong()).isEqualTo(ids.get("Maggi Masala@14"));
    }

    @Test
    void aProductCoveringLittleOfTheLineIsMarkedToCheck_whenNoShortNameWasRead() throws Exception {
        // The read gave EVERYDAY no short name: the firm's "Everyday" covers 1 of its 3 words.
        JsonNode r = line(rows(), "EVERYDAY DAIRY WHITENER 400G POUCH");
        assertThat(r.path("match").path("id").asLong()).isEqualTo(ids.get("Everyday@215"));
        assertThat(r.path("values").path("check_match").asBoolean()).isTrue();
        assertThat(r.path("notes").toString()).contains("Matched to Everyday by part of its name: check it's this item");
    }

    @Test
    void aLineAtAnMrpTheFirmHasNoneOfFindsNone() throws Exception {
        JsonNode rows = rows();
        for (String line : new String[] {"MAGGI 2MIN MASALA 280G 4PK 24X", "CERELAC MULTIGRAIN DAL VEG STG3 300G"}) {
            JsonNode r = line(rows, line);
            assertThat(r.path("match").isNull() || r.path("match").isMissingNode()).as(line).isTrue();
            assertThat(r.path("values").has("choices")).as(line).isFalse();
        }
    }

    // ── The hard cases' bill (edge-ssd-1190.pdf) ──

    private JsonNode edgeRows() throws Exception {
        return read(file("/imports/universal/edge-ssd-1190.pdf"), 7);
    }

    @Test
    void theAiNamingAnotherKindMarksTheMatchToCheck() throws Exception {
        // A Maggi ketchup sachet at 5, the firm having only its "Maggi" noodles at 5: its words fit
        // "Maggi", the AI reads it as "Maggi Ketchup", so it's checked, never quietly the noodles.
        JsonNode r = line(edgeRows(), "MAGGI TOMATO KETCHUP SACHET 5/-");
        assertThat(r.path("match").path("id").asLong()).isEqualTo(ids.get("Maggi@5"));
        assertThat(r.path("values").path("check_match").asBoolean()).isTrue();
        assertThat(r.path("notes").toString()).contains("The bill's item reads as Maggi Ketchup, matched to Maggi: check it's this item");
        assertThat(r.path("values").path("ai_short_name").asString()).isEqualTo("Maggi Ketchup");
    }

    @Test
    void aBrandOnlyNameTheAiAgreesWithIsNotAsked() throws Exception {
        // "LUX SOFT TOUCH SOAP 41G": the firm's "Lux" is 1 of its 4 words, but the AI says "Lux" too.
        JsonNode r = line(edgeRows(), "LUX SOFT TOUCH SOAP 41G");
        assertThat(r.path("match").path("id").asLong()).isEqualTo(ids.get("Lux@10"));
        assertThat(r.path("values").path("check_match").asBoolean()).isFalse();
        assertThat(r.path("values").path("short_name").asString()).isEqualTo("Lux");
    }

    @Test
    void aBrandOnlyNameWithNoShortNameReadIsAsked() throws Exception {
        JsonNode r = line(edgeRows(), "LIFEBUOY TOTAL 10 SOAP 41G");
        assertThat(r.path("match").path("id").asLong()).isEqualTo(ids.get("Lifebuoy@10"));
        assertThat(r.path("values").path("check_match").asBoolean()).isTrue();
    }

    @Test
    void anInactiveProductIsNeverMatched() throws Exception {
        jdbc.update("UPDATE products SET is_active = false WHERE id = ?", ids.get("Munch@5"));
        JsonNode r = line(edgeRows(), "MUNCH 5/- 8.9G 60X");
        assertThat(r.path("match").path("id").asLong()).isNotEqualTo(ids.get("Munch@5"));
        assertThat(r.path("values").has("choices")).isFalse();
    }

    @Test
    void aLineWithNoMrpIsLeftToTheOldMatching_neverAskedHere() throws Exception {
        // Kit Kat is at 10 and at 50 in the firm: with no MRP on the line, the own-names step can't tell.
        JsonNode r = line(edgeRows(), "KIT KAT 2F 24X IN");
        assertThat(r.path("values").has("choices")).isFalse();
        assertThat(r.path("values").path("check_match").asBoolean()).isFalse();
    }

    @Test
    void aSizeAndAStageTellTheFirmsProductsApart() throws Exception {
        JsonNode rows = edgeRows();
        JsonNode pav = line(rows, "EVEREST PAV BHAJI MASALA 100G");
        assertThat(pav.path("match").path("id").asLong()).isEqualTo(ids.get("Pav Bhaji Masala 100g@64"));
        JsonNode nan = line(rows, "NAN PRO 2 400G");
        assertThat(nan.path("match").path("id").asLong()).isEqualTo(ids.get("Nan Pro 2@755"));
        assertThat(nan.path("values").path("check_match").asBoolean()).isFalse();
    }

    @Test
    void readingTheBillAgainGivesTheSameAnswers() throws Exception {
        String first = answers(edgeRows());
        assertThat(answers(edgeRows())).isEqualTo(first);
        String nestle = answers(rows());
        assertThat(answers(rows())).isEqualTo(nestle);
    }

    private static String answers(JsonNode rows) {
        StringBuilder sb = new StringBuilder();
        for (JsonNode r : rows) {
            sb.append(r.path("values").path("name").asString()).append(" -> ")
                    .append(unmatched(r) ? "-" : r.path("match").path("id").asString())
                    .append(" ").append(r.path("values").path("choices").toString())
                    .append(" ").append(r.path("values").path("check_match").asBoolean()).append('\n');
        }
        return sb.toString();
    }

    @Test
    void anotherFirmsProductsAreNeverMatched() throws Exception {
        // The same owner's other firm has none of these products: every line is new there.
        MvcResult r = upload(owner, firmB, "/api/v1/imports/read?target=PURCHASE_LINES", "SSD-1187.pdf", "application/pdf", bill());
        assertThat(status(r)).as(r.getResponse().getContentAsString()).isEqualTo(200);
        for (JsonNode row : body(r).path("preview").path("rows")) {
            assertThat(row.path("values").has("choices")).isFalse();
            JsonNode m = row.path("match");
            if (m.isMissingNode() || m.isNull()) continue;
            assertThat(ids.values()).doesNotContain(m.path("id").asLong());
        }
    }
}
