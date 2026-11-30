package com.server.astra;

import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MvcResult;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * AS-22: CsvParserService.parseInt (line 210) is Integer.parseInt, so "12.00" fails and the
 * cell becomes null; ProductService.bulkImport (line 244) stores null as 0, with no error.
 * <p>
 * Correct behaviour: "12.00" imports as 12 units and, since quantities are decimal (27 Oct 2026),
 * "12.5" as 12.5; a quantity that isn't a number is reported for its row, never a silent 0.
 */
class Astra22ImportDecimalQuantityTest extends AstraTestBase {

    @Test
    void aQuantityWrittenWithDecimalsImportsAsThatQuantity() throws Exception {
        String csv = "name,quantity,price,mrp\nRice,12.00,100,120\nHaldi,12.5,180,200\nJeera,lots,300,320\n";
        MvcResult r = listImport(owner, firmA, "PRODUCTS", "items.csv", "text/csv",
                csv.getBytes(StandardCharsets.UTF_8));
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT lower(name) AS name, stock_quantity FROM products WHERE shop_id = ? AND lower(name) IN ('rice', 'haldi', 'jeera')",
                firmA.getId());
        log("AS-22", "import of 'Rice,12.00,100', 'Haldi,12.5,180', 'Jeera,lots,300' -> HTTP " + status(r) + " "
                + r.getResponse().getContentAsString() + "; stored: " + rows);
        assertStatus(r, 201);
        Map<String, BigDecimal> stock = new java.util.HashMap<>();
        rows.forEach(row -> stock.put((String) row.get("name"), (BigDecimal) row.get("stock_quantity")));
        assertThat(stock).containsOnlyKeys("rice", "haldi");
        assertThat(stock.get("rice")).as("opening stock from '12.00'").isEqualByComparingTo("12");
        assertThat(stock.get("haldi")).as("opening stock from '12.5'").isEqualByComparingTo("12.5");
        assertThat(body(r).path("errors").toString()).as("'lots' is reported, not imported as 0").contains("Jeera");
    }
}
