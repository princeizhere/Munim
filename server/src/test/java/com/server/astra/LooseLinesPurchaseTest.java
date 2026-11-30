package com.server.astra;

import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;

import java.io.InputStream;
import java.math.BigDecimal;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * Owner, 22 Nov 2026: a supplier's bill line with cases and loose pieces ("2 CS + 5 EA") shows as a
 * line of cases and a line of pieces, as the company's bill prints it. Read as Update Inventory reads a
 * bill (imports/universal/loose-ssd-1195.pdf, the AI's answer stored), then saved as the review sends
 * the two lines.
 * <p>
 * Correct: the read keeps the line in pieces (53), its loose pieces apart (5), its case (CS of 24) and
 * a piece's cost; the purchase of the two lines makes one product, remembers its case (from the cases'
 * line, the first), and adds all 53 pieces to its stock.
 */
class LooseLinesPurchaseTest extends R2TestBase {

    private static byte[] bill() throws Exception {
        try (InputStream in = Objects.requireNonNull(
                LooseLinesPurchaseTest.class.getResourceAsStream("/imports/universal/loose-ssd-1195.pdf"))) {
            return in.readAllBytes();
        }
    }

    private static JsonNode line(JsonNode rows, String name) {
        for (JsonNode r : rows) if (name.equals(r.path("values").path("name").asString())) return r;
        throw new AssertionError("No line " + name);
    }

    @Test
    void aLineOfCasesAndLoosePieces_isReadInPieces_theLooseKeptApart() throws Exception {
        MvcResult r = upload(owner, firmA, "/api/v1/imports/read?target=PURCHASE_LINES", "SSD-1195.pdf", "application/pdf", bill());
        assertThat(status(r)).as(r.getResponse().getContentAsString()).isEqualTo(200);
        JsonNode rows = body(r).path("preview").path("rows");
        assertThat(rows.size()).isEqualTo(2);

        JsonNode cerelac = line(rows, "CERELAC STG1 Wheat Apple 24x300g WS IN").path("values");
        assertThat(cerelac.path("qty").decimalValue()).isEqualByComparingTo("53");
        assertThat(cerelac.path("loose").decimalValue()).isEqualByComparingTo("5");
        assertThat(cerelac.path("case_unit").asString()).isEqualTo("CS");
        assertThat(cerelac.path("case_size").decimalValue()).isEqualByComparingTo("24");
        assertThat(cerelac.path("cost_price").decimalValue()).isEqualByComparingTo("244.65");

        JsonNode munch = line(rows, "MUNCH 5/- 8.9G 60X").path("values");
        assertThat(munch.path("qty").decimalValue()).isEqualByComparingTo("240");
        assertThat(munch.has("loose")).isFalse();
    }

    @Test
    void theCasesLineAndTheLooseLine_saveAsOneProduct_allItsPiecesInStock() throws Exception {
        long supplierId = supplier(firmA, "Shree Sai");
        String name = "Cerelac 1 Loose " + run;
        Map<String, Object> cases = new HashMap<>();
        cases.put("newProduct", Map.of("name", name, "unit", "PC", "sellingPrice", 260));
        cases.put("quantity", 48);
        cases.put("costPrice", 244.65);
        cases.put("mrp", 280);
        cases.put("caseUnit", "CS");
        cases.put("caseSize", 24);
        Map<String, Object> loose = new HashMap<>();
        loose.put("newProduct", Map.of("name", name, "unit", "PC", "sellingPrice", 260));
        loose.put("quantity", 5);
        loose.put("costPrice", 244.65);
        loose.put("mrp", 280);
        Map<String, Object> req = new HashMap<>();
        req.put("supplierId", supplierId);
        req.put("items", List.of(cases, loose));
        req.put("paidAmount", 0);

        MvcResult saved = call(owner, firmA, post("/api/v1/purchases"), req);
        assertThat(status(saved)).as(saved.getResponse().getContentAsString()).isEqualTo(201);
        JsonNode items = body(saved).path("items");
        assertThat(items.size()).isEqualTo(2);
        long product = items.get(0).path("productId").asLong();
        assertThat(items.get(1).path("productId").asLong()).as("one product for both lines").isEqualTo(product);

        Map<String, Object> p = jdbc.queryForMap("SELECT stock_quantity, pack_unit, pack_size FROM products WHERE id = ?", product);
        assertThat((BigDecimal) p.get("stock_quantity")).isEqualByComparingTo("53");
        assertThat(p.get("pack_unit")).isEqualTo("CS");
        assertThat((BigDecimal) p.get("pack_size")).isEqualByComparingTo("24");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM products WHERE shop_id = ? AND name = ?", Integer.class,
                firmA.getId(), name)).isEqualTo(1);
    }
}
