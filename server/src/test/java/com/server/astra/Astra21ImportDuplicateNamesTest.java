package com.server.astra;

import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MvcResult;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * AS-21: ProductService.bulkImport builds existingNames once before the loop (lines 219-222)
 * and never adds the names it inserts, and nothing in the schema makes a product name unique
 * per firm. Two identical rows in one file become two products.
 * <p>
 * Correct behaviour: one Rice product; the repeated row is skipped (reported) like a name
 * that already existed.
 */
class Astra21ImportDuplicateNamesTest extends AstraTestBase {

    @Test
    void aNameRepeatedInOneFileIsImportedOnce() throws Exception {
        String csv = "name,quantity,price,mrp\nRice,10,50,60\nRice,10,50,60\n";
        MvcResult r = listImport(owner, firmA, "PRODUCTS", "items.csv", "text/csv",
                csv.getBytes(StandardCharsets.UTF_8));
        assertStatus(r, 201);
        List<Map<String, Object>> rice = jdbc.queryForList(
                "SELECT id, stock_quantity FROM products WHERE shop_id = ? AND lower(name) = 'rice' ORDER BY id", firmA.getId());
        log("AS-21", "import of two identical 'Rice,10,50' rows -> HTTP " + status(r) + " " + r.getResponse().getContentAsString());
        log("AS-21", "Rice products in the firm: " + rice + " (expected one)");
        assertThat(rice).as("Rice products after the import").hasSize(1);
    }
}
