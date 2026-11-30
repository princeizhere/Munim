package com.server.astra;

import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * Owner, 22 Nov 2026: a supplier's bill that says "10 BOX" but never the pieces in a box is asked once
 * in the review ("BOX of ?"); the answer is saved on the product, so later bills fill it themselves.
 * The review sends the line in pieces with its box (caseUnit, caseSize); the purchase saves the box on
 * the product when it has none, and never replaces one it has.
 */
class BoxSizeRememberedTest extends R2TestBase {

    private Map<String, Object> line(long productId, int pieces, double cost, int mrp, String caseUnit, Integer caseSize) {
        Map<String, Object> l = new HashMap<>();
        l.put("productId", productId);
        l.put("quantity", pieces);
        l.put("costPrice", cost);
        l.put("mrp", mrp);
        if (caseUnit != null) l.put("caseUnit", caseUnit);
        if (caseSize != null) l.put("caseSize", caseSize);
        return l;
    }

    private JsonNode buy(long supplierId, Map<String, Object> line) throws Exception {
        Map<String, Object> req = new HashMap<>();
        req.put("supplierId", supplierId);
        req.put("items", List.of(line));
        req.put("paidAmount", 0);
        MvcResult r = call(owner, firmA, post("/api/v1/purchases"), req);
        assertThat(status(r)).as(r.getResponse().getContentAsString()).isEqualTo(201);
        return body(r);
    }

    private JsonNode product(long id) throws Exception {
        MvcResult r = call(owner, firmA, get("/api/v1/products/" + id));
        assertThat(status(r)).isEqualTo(200);
        return body(r);
    }

    @Test
    void theAnswerIsSavedOnTheProduct_andKeptByLaterBills() throws Exception {
        long supplierId = supplier(firmA, "Radhey Traders");
        long oil = product(firmA, "Radhey Oil 1L " + run, 150, 0, Map.of("unit", "PC", "mrp", 165));

        // 10 BOX, answered 12: 120 pieces at 150 (1,800 a box), the box saved.
        buy(supplierId, line(oil, 120, 150.00, 165, "BOX", 12));
        JsonNode p = product(oil);
        assertThat(p.path("packUnit").asString()).isEqualTo("BOX");
        assertThat(p.path("packSize").decimalValue()).isEqualByComparingTo("12");
        assertThat(p.path("stockQuantity").decimalValue()).isEqualByComparingTo("120");
        assertThat(p.path("unit").asString()).as("still counted in pieces").isEqualTo("PC");

        // The next bill's 5 BOX comes in as 60 pieces (the review used the saved 12); a different count
        // sent with it never replaces the product's box.
        buy(supplierId, line(oil, 60, 150.00, 165, "BOX", 24));
        p = product(oil);
        assertThat(p.path("packSize").decimalValue()).isEqualByComparingTo("12");
        assertThat(p.path("stockQuantity").decimalValue()).isEqualByComparingTo("180");
    }

    @Test
    void aLineWithNoBox_leavesTheProductWithout() throws Exception {
        long supplierId = supplier(firmA, "Radhey Traders");
        long oil = product(firmA, "Radhey Oil 5L " + run, 700, 0, Map.of("unit", "PC", "mrp", 800));
        buy(supplierId, line(oil, 10, 650.00, 800, null, null));
        JsonNode p = product(oil);
        assertThat(p.path("packUnit").isNull() || p.path("packUnit").isMissingNode()).isTrue();
        assertThat(p.path("stockQuantity").decimalValue()).isEqualByComparingTo("10");
    }

    @Test
    void aBoxOfOnePieceIsRefused_nothingSaved() throws Exception {
        long supplierId = supplier(firmA, "Radhey Traders");
        long oil = product(firmA, "Radhey Oil 2L " + run, 300, 0, Map.of("unit", "PC", "mrp", 320));
        Map<String, Object> req = new HashMap<>();
        req.put("supplierId", supplierId);
        req.put("items", List.of(line(oil, 10, 280.00, 320, "BOX", 1)));
        req.put("paidAmount", 0);
        MvcResult r = call(owner, firmA, post("/api/v1/purchases"), req);
        assertThat(status(r)).isEqualTo(400);
        assertThat(r.getResponse().getContentAsString()).contains("A big unit has at least 2 pieces");
        JsonNode p = product(oil);
        assertThat(p.path("packUnit").isNull() || p.path("packUnit").isMissingNode()).isTrue();
        assertThat(new BigDecimal(p.path("stockQuantity").asString("0"))).isEqualByComparingTo("0");
    }
}
