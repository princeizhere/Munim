package com.server.multifirm;

import tools.jackson.databind.JsonNode;
import com.server.dto.voice.VoiceCommandResponse;
import com.server.service.CommandParserService;
import com.server.util.BusinessZone;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.datasource.init.ScriptUtils;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MvcResult;

import javax.sql.DataSource;
import java.io.InputStream;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

/**
 * Decimal quantities everywhere (27 Oct 2026): a trader sells 2.5 kg haldi or 1.5 litres oil.
 * Billing, editing, returns, purchases, transfers and Quick Adjust move parts of a unit; each
 * line total is quantity × price to the paisa (half up); the bill's PDF and share text show 2.5;
 * the column change in data.sql is safe to run again; a Tally import keeps 50.5; voice hears
 * "dhai kilo" as 2.5.
 */
class DecimalQuantityTest extends VerifyFixtures {

    @Autowired private DataSource dataSource;
    @Autowired private CommandParserService parser;

    private static BigDecimal q(String v) {
        return new BigDecimal(v);
    }

    /** A product of firm A at {@code price} with {@code stock} units in the default godown. */
    private long product(String name, String price, String stock) throws Exception {
        MvcResult r = call(owner, firmA, post("/api/v1/products"), Map.of(
                "name", name + " " + run + " " + seq(), "sellingPrice", q(price), "stockQuantity", q(stock), "unit", "kg"));
        assertStatus(r, 201);
        return body(r).path("id").asLong();
    }

    private BigDecimal stockOf(long productId) {
        return jdbc.queryForObject("SELECT stock_quantity FROM products WHERE id = ?", BigDecimal.class, productId);
    }

    private BigDecimal inGodown(long productId, long warehouseId) {
        return jdbc.queryForObject("SELECT COALESCE(SUM(quantity), 0) FROM warehouse_stock WHERE product_id = ? AND warehouse_id = ?",
                BigDecimal.class, productId, warehouseId);
    }

    private long defaultGodown() {
        return jdbc.queryForObject("SELECT id FROM warehouses WHERE shop_id = ? AND is_default", Long.class, firmA.getId());
    }

    /** A bill to customer A, nothing paid. */
    private JsonNode bill(long productId, String quantity) throws Exception {
        MvcResult r = call(owner, firmA, post("/api/v1/bills"), Map.of(
                "customerId", customerA.getId(), "paidAmount", 0,
                "items", List.of(Map.of("productId", productId, "quantity", q(quantity)))));
        assertStatus(r, 201);
        return body(r);
    }

    @Test
    void billing2point5Kg_takesTheStockFrom10To7point5_atQuantityTimesPrice() throws Exception {
        long haldi = product("Haldi", "33.33", "10");

        JsonNode bill = bill(haldi, "2.5");
        JsonNode line = bill.path("items").get(0);
        assertThat(line.path("quantity").decimalValue()).isEqualByComparingTo("2.5");
        // 2.5 × 33.33 = 83.325, to the paisa half up.
        assertThat(line.path("totalPrice").decimalValue()).isEqualByComparingTo("83.33");
        // The bill rounds to the nearest rupee (on by default, 5 Nov 2026).
        assertThat(bill.path("subtotal").decimalValue()).isEqualByComparingTo("83.33");
        assertThat(bill.path("roundOff").decimalValue()).isEqualByComparingTo("-0.33");
        assertThat(bill.path("totalAmount").decimalValue()).isEqualByComparingTo("83");
        assertThat(customerDue(customerA.getId())).isEqualByComparingTo("83");

        assertThat(stockOf(haldi)).isEqualByComparingTo("7.5");
        assertThat(inGodown(haldi, defaultGodown())).isEqualByComparingTo("7.5");
        Map<String, Object> moved = jdbc.queryForMap("SELECT quantity_change, stock_before, stock_after FROM stock_history "
                + "WHERE product_id = ? AND change_type = 'SALE'", haldi);
        assertThat((BigDecimal) moved.get("quantity_change")).isEqualByComparingTo("-2.5");
        assertThat((BigDecimal) moved.get("stock_before")).isEqualByComparingTo("10");
        assertThat((BigDecimal) moved.get("stock_after")).isEqualByComparingTo("7.5");

        // The bill as shared: the PDF and the WhatsApp text say 2.5, never 2.500 or 3.
        long billId = bill.path("id").asLong();
        MvcResult pdf = call(owner, firmA, get("/api/v1/bills/" + billId + "/pdf"));
        assertStatus(pdf, 200);
        try (PDDocument doc = Loader.loadPDF(pdf.getResponse().getContentAsByteArray())) {
            String text = new PDFTextStripper().getText(doc);
            assertThat(text).contains("2.5").contains("83.33").doesNotContain("2.500");
        }
        String share = body(call(owner, firmA, get("/api/v1/bills/" + billId + "/share-text"))).path("text").asString();
        assertThat(share).contains(" × 2.5 kg @ Rs 33.33 = Rs 83.33");

    }

    @Test
    void editingABill_from2point5To1point25_putsBack1point25() throws Exception {
        long haldi = product("Haldi", "33.33", "10");
        JsonNode bill = bill(haldi, "2.5");

        MvcResult edit = call(owner, firmA, put("/api/v1/bills/" + bill.path("id").asLong()), Map.of(
                "customerId", customerA.getId(),
                "items", List.of(Map.of("productId", haldi, "quantity", q("1.25")))));
        assertStatus(edit, 200);
        JsonNode line = body(edit).path("items").get(0);
        assertThat(line.path("quantity").decimalValue()).isEqualByComparingTo("1.25");
        // 1.25 × 33.33 = 41.6625 -> 41.66.
        assertThat(line.path("totalPrice").decimalValue()).isEqualByComparingTo("41.66");
        assertThat(body(edit).path("roundOff").decimalValue()).isEqualByComparingTo("0.34");
        assertThat(body(edit).path("totalAmount").decimalValue()).isEqualByComparingTo("42");
        assertThat(stockOf(haldi)).isEqualByComparingTo("8.75");
        assertThat(inGodown(haldi, defaultGodown())).isEqualByComparingTo("8.75");
        // The rounded total is owed, as on a new bill.
        assertThat(customerDue(customerA.getId())).isEqualByComparingTo("42");
    }

    @Test
    void returning0point5_ofA2point5Line_andNeverMoreThanWasSold() throws Exception {
        long haldi = product("Haldi", "33.33", "10");
        JsonNode bill = bill(haldi, "2.5");
        long billId = bill.path("id").asLong();
        long itemId = bill.path("items").get(0).path("id").asLong();

        MvcResult back = call(owner, firmA, post("/api/v1/bills/" + billId + "/returns"),
                Map.of("items", List.of(Map.of("billItemId", itemId, "quantity", q("0.5")))));
        assertStatus(back, 201);
        JsonNode line = body(back).path("items").get(0);
        assertThat(line.path("returnedQuantity").decimalValue()).isEqualByComparingTo("0.5");
        // The return's line: 0.5 × 33.33 = 16.665 -> 16.67, to the paisa half up.
        assertThat(jdbc.queryForObject("SELECT total_price FROM sale_return_items WHERE bill_item_id = ?", BigDecimal.class, itemId))
                .isEqualByComparingTo("16.67");
        // The bill came to Rs 83 (83.33 rounded off), so 0.5 of the 2.5 is a fifth of it: Rs 16.60, taken off the due.
        assertThat(body(back).path("returnedAmount").decimalValue()).isEqualByComparingTo("16.60");
        assertThat(customerDue(customerA.getId())).isEqualByComparingTo("66.40");
        assertThat(stockOf(haldi)).isEqualByComparingTo("8");

        // 2 kg are left on the line: 2.001 is refused, in plain words.
        MvcResult tooMuch = call(owner, firmA, post("/api/v1/bills/" + billId + "/returns"),
                Map.of("items", List.of(Map.of("billItemId", itemId, "quantity", q("2.001")))));
        assertStatus(tooMuch, 400);
        assertThat(body(tooMuch).path("error").asString()).contains("Only 2 of").contains("sold 2.5, already returned 0.5");

        MvcResult rest = call(owner, firmA, post("/api/v1/bills/" + billId + "/returns"),
                Map.of("items", List.of(Map.of("billItemId", itemId, "quantity", q("2")))));
        assertStatus(rest, 201);
        assertThat(body(rest).path("returnedAmount").decimalValue()).as("everything returned nets to the bill total")
                .isEqualByComparingTo("83");
        assertThat(customerDue(customerA.getId())).isEqualByComparingTo("0");
        assertThat(stockOf(haldi)).isEqualByComparingTo("10");
    }

    @Test
    void aPurchaseOf12point75_addsThatMuchStock_atQuantityTimesCost() throws Exception {
        long oil = product("Mustard Oil", "180", "0");
        long supplier = supplier(firmA, "Oil Mill");
        MvcResult r = call(owner, firmA, post("/api/v1/purchases"), Map.of(
                "supplierId", supplier, "paidAmount", 0,
                "items", List.of(Map.of("productId", oil, "quantity", q("12.75"), "costPrice", q("19.99"), "mrp", q("200")))));
        assertStatus(r, 201);
        // 12.75 × 19.99 = 254.8725 -> 254.87.
        assertThat(body(r).path("items").get(0).path("quantity").decimalValue()).isEqualByComparingTo("12.75");
        assertThat(body(r).path("totalAmount").decimalValue()).isEqualByComparingTo("254.87");
        assertThat(supplierDue(supplier)).isEqualByComparingTo("254.87");
        assertThat(stockOf(oil)).isEqualByComparingTo("12.75");

        // Cancelled, the same 12.75 leaves again.
        assertStatus(call(owner, firmA, patch("/api/v1/purchases/" + body(r).path("id").asLong() + "/cancel")), 200);
        assertThat(stockOf(oil)).isEqualByComparingTo("0");
    }

    @Test
    void aTransferOf3point5_betweenGodowns_andQuickAdjustOf0point5() throws Exception {
        long haldi = product("Haldi", "40", "10");
        long main = defaultGodown();
        MvcResult made = call(owner, firmA, post("/api/v1/warehouses"), Map.of("name", "Back Godown " + run));
        assertThat(made.getResponse().getStatus()).isIn(200, 201);
        long back = body(made).path("id").asLong();

        MvcResult moved = call(owner, firmA, post("/api/v1/inventory/transfer"), Map.of(
                "fromWarehouseId", main, "toWarehouseId", back,
                "items", List.of(Map.of("productId", haldi, "quantity", q("3.5")))));
        assertStatus(moved, 204);
        assertThat(inGodown(haldi, main)).isEqualByComparingTo("6.5");
        assertThat(inGodown(haldi, back)).isEqualByComparingTo("3.5");
        assertThat(stockOf(haldi)).as("a transfer doesn't change the total").isEqualByComparingTo("10");
        JsonNode godowns = body(call(owner, firmA, get("/api/v1/warehouses?withTotals=true")));
        for (JsonNode g : godowns) {
            if (g.path("id").asLong() == back) assertThat(g.path("productCount").asLong()).isEqualTo(1);
        }

        // Quick Adjust takes 0.5, checked against the stock that was on screen.
        MvcResult adjusted = call(owner, firmA, post("/api/v1/inventory/adjust"), Map.of(
                "productId", haldi, "warehouseId", back, "quantityChange", q("0.5"), "expectedQuantity", q("3.5")));
        assertThat(adjusted.getResponse().getStatus()).as(adjusted.getResponse().getContentAsString()).isIn(200, 204);
        assertThat(inGodown(haldi, back)).isEqualByComparingTo("4");
        assertThat(stockOf(haldi)).isEqualByComparingTo("10.5");
        MvcResult stale = call(owner, firmA, post("/api/v1/inventory/adjust"), Map.of(
                "productId", haldi, "warehouseId", back, "quantityChange", q("-0.25"), "expectedQuantity", q("3.5")));
        assertStatus(stale, 409);
        assertThat(body(stale).path("error").asString()).contains("changed to 4 since");
    }

    @Test
    void aQuantityIsMoreThan0_withAtMost3Decimals_andNotHuge_inPlainWords() throws Exception {
        long haldi = product("Haldi", "40", "10");
        Map<String, String> said = new HashMap<>();
        for (String bad : List.of("0", "-1", "2.5001", "10000000.5")) {
            Map<String, Object> item = Map.of("productId", haldi, "quantity", q(bad));
            MvcResult r = call(owner, firmA, post("/api/v1/bills"), Map.of("customerId", customerA.getId(), "paidAmount", 0,
                    "items", List.of(item)));
            assertStatus(r, 400);
            said.put(bad, body(r).path("details").path("items[0].quantity").asString());
        }
        assertThat(said).containsEntry("0", "Quantity must be more than 0")
                .containsEntry("-1", "Quantity must be more than 0")
                .containsEntry("2.5001", "Quantity can have at most 3 decimals")
                .containsEntry("10000000.5", "Quantity is too large");
        assertThat(stockOf(haldi)).isEqualByComparingTo("10");
    }

    /** data.sql's column change, on columns still whole numbers as before: once, then nothing; values kept. */
    @Test
    void theColumnChange_runsOnLiveData_andTwiceIsSafe() throws Exception {
        long haldi = product("Haldi", "40", "7");
        try (Connection c = dataSource.getConnection()) {
            c.setAutoCommit(false);
            try (Statement s = c.createStatement()) {
                // As before 27 Oct 2026 (in this transaction only; rolled back below).
                s.execute("ALTER TABLE products ALTER COLUMN stock_quantity TYPE integer, ALTER COLUMN low_stock_threshold TYPE integer");
                s.execute("ALTER TABLE stock_history ALTER COLUMN quantity_change TYPE integer, "
                        + "ALTER COLUMN stock_before TYPE integer, ALTER COLUMN stock_after TYPE integer");
                s.execute("ALTER TABLE warehouse_stock ALTER COLUMN quantity TYPE integer");
                assertThat(wholeColumns(s)).isEqualTo(6);

                ScriptUtils.executeSqlScript(c, new ClassPathResource("data.sql"));
                assertThat(wholeColumns(s)).as("every quantity column is numeric(12,3)").isZero();
                long products = fileNode(s, "products"), history = fileNode(s, "stock_history");

                ScriptUtils.executeSqlScript(c, new ClassPathResource("data.sql"));
                assertThat(fileNode(s, "products")).as("run again: products not rewritten").isEqualTo(products);
                assertThat(fileNode(s, "stock_history")).as("run again: stock_history not rewritten").isEqualTo(history);

                try (ResultSet rs = s.executeQuery("SELECT stock_quantity FROM products WHERE id = " + haldi)) {
                    rs.next();
                    assertThat(rs.getBigDecimal(1)).as("the whole number kept").isEqualByComparingTo("7");
                }
                s.execute("UPDATE products SET stock_quantity = 2.5 WHERE id = " + haldi);
                try (ResultSet rs = s.executeQuery("SELECT stock_quantity FROM products WHERE id = " + haldi)) {
                    rs.next();
                    assertThat(rs.getBigDecimal(1)).as("now holds parts of a unit").isEqualByComparingTo("2.5");
                }
            } finally {
                c.rollback();
                c.setAutoCommit(true);
            }
        }
        assertThat(stockOf(haldi)).isEqualByComparingTo("7");
    }

    private static int wholeColumns(Statement s) throws Exception {
        try (ResultSet rs = s.executeQuery("""
                SELECT count(*) FROM information_schema.columns
                 WHERE table_schema = current_schema()
                   AND (table_name, column_name) IN (
                         ('products', 'stock_quantity'), ('products', 'low_stock_threshold'),
                         ('warehouse_stock', 'quantity'), ('stock_history', 'quantity_change'),
                         ('stock_history', 'stock_before'), ('stock_history', 'stock_after'),
                         ('bill_items', 'quantity'), ('bill_items', 'returned_quantity'),
                         ('sale_return_items', 'quantity'), ('purchase_items', 'quantity'),
                         ('purchase_plans', 'quantity'), ('customer_order_items', 'quantity'))
                   AND NOT (data_type = 'numeric' AND numeric_precision = 12 AND numeric_scale = 3)""")) {
            rs.next();
            return rs.getInt(1);
        }
    }

    private static long fileNode(Statement s, String table) throws Exception {
        try (ResultSet rs = s.executeQuery("SELECT pg_relation_filenode('" + table + "')")) {
            rs.next();
            return rs.getLong(1);
        }
    }

    @Test
    void aTallyImport_keeps50point5kg() throws Exception {
        byte[] xml;
        try (InputStream in = DecimalQuantityTest.class.getResourceAsStream("/imports/tally-masters.xml")) {
            xml = in.readAllBytes();
        }
        MvcResult r = listImport(owner, firmA, "products", "Master.xml", "application/octet-stream", xml, null);
        assertStatus(r, 201);
        assertThat(body(r).path("errors").toString()).doesNotContain("rounded");
        Map<String, Object> haldi = jdbc.queryForMap("SELECT id, stock_quantity, unit FROM products WHERE shop_id = ? AND name = ?",
                firmA.getId(), "हल्दी पाउडर 1 किग्रा");
        assertThat((BigDecimal) haldi.get("stock_quantity")).isEqualByComparingTo("50.5");
        assertThat(haldi.get("unit")).isEqualTo("kg");
        assertThat(jdbc.queryForObject("SELECT SUM(quantity) FROM warehouse_stock WHERE product_id = ?", BigDecimal.class,
                haldi.get("id"))).isEqualByComparingTo("50.5");
    }

    private VoiceCommandResponse heard(String text) {
        List<VoiceCommandResponse> rs = parser.parseCommandWithAlternatives(text, null, firmA.getId());
        assertThat(rs).as(text).hasSize(1);
        return rs.get(0);
    }

    /** The voice fallback parser (and the REST parse-command) hears fractions as decimals. */
    @Test
    void voiceHearsFractions_dhaiKiloIs2point5() throws Exception {
        product("Haldi", "180", "50");
        product("Tel", "150", "50");
        Map<String, String> cases = new java.util.LinkedHashMap<>();
        cases.put("dhai kilo haldi", "2.5");
        cases.put("dedh kilo haldi", "1.5");
        cases.put("sawa kilo haldi", "1.25");
        cases.put("paune do kilo haldi", "1.75");
        cases.put("saade teen kilo haldi", "3.5");
        cases.put("aadha kilo haldi", "0.5");
        cases.put("paav kilo haldi", "0.25");
        cases.put("haldi 2.5 kg", "2.5");
        cases.put("2.5 kg haldi daal do", "2.5");
        cases.put("dedh litre tel", "1.5");
        cases.put("do kilo haldi", "2");
        Map<String, String> got = new java.util.LinkedHashMap<>();
        cases.keySet().forEach(t -> {
            VoiceCommandResponse r = heard(t);
            got.put(t, (r.isMatched() ? "" : "unmatched ") + (r.getQuantity() == null ? null : r.getQuantity().stripTrailingZeros().toPlainString()));
        });
        assertThat(got).isEqualTo(cases);

        VoiceCommandResponse priced = heard("dedh sau wala haldi");
        assertThat(priced.getPrice()).as("dedh sau is still Rs 150").isEqualByComparingTo("150");
        assertThat(priced.getQuantity()).isEqualByComparingTo("1");
        VoiceCommandResponse edit = heard("haldi ki quantity dhai karo");
        assertThat(edit.getAction()).isEqualTo("EDIT_QTY");
        assertThat(edit.getQuantity()).isEqualByComparingTo("2.5");
    }
}
