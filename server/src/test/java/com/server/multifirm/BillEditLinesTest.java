package com.server.multifirm;

import tools.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MvcResult;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

/**
 * A bill edit diffs its lines (31 Oct 2026): a line the edit still has keeps its row (its id), written
 * only where it changed; a line added is inserted; a line taken off is deleted. Stock moves only by the
 * difference, and a kept line stays in the godown it went out from. When keeping the rows wouldn't list
 * the lines in the edit's order (lines moved), they're written again, as before.
 */
class BillEditLinesTest extends VerifyFixtures {

    // ───────────────────────────────────────────────────────────── helpers ──

    private long product(String name, long price, int stock) throws Exception {
        return product(firmA, name, price, stock, null);
    }

    private static Map<String, Object> item(long product, Object qty) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("productId", product);
        m.put("quantity", qty);
        return m;
    }

    private static Map<String, Object> typedIn(String name, Object qty, long price) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("customName", name);
        m.put("quantity", qty);
        m.put("unitPrice", price);
        return m;
    }

    private JsonNode bill(Object... items) throws Exception {
        MvcResult r = call(owner, firmA, post("/api/v1/bills"),
                Map.of("customerId", customerA.getId(), "items", List.of(items), "paidAmount", 0));
        assertStatus(r, 201);
        return body(r);
    }

    private JsonNode edited(long billId, Object... items) throws Exception {
        MvcResult r = call(owner, firmA, put("/api/v1/bills/" + billId),
                Map.of("customerId", customerA.getId(), "items", List.of(items)));
        assertStatus(r, 200);
        return body(r);
    }

    private static long line(JsonNode bill, long productId) {
        for (JsonNode i : bill.path("items")) if (i.path("productId").asLong() == productId) return i.path("id").asLong();
        throw new AssertionError("no line for product " + productId + " in " + bill);
    }

    private static long typedLine(JsonNode bill, String name) {
        for (JsonNode i : bill.path("items")) if (i.path("productName").asString().equals(name)) return i.path("id").asLong();
        throw new AssertionError("no line " + name + " in " + bill);
    }

    /** The bill's lines as its panel lists them (GET, oldest first): product ids, 0 for a typed-in line. */
    private List<Long> listed(long billId) throws Exception {
        MvcResult r = call(owner, firmA, GET("/api/v1/bills/" + billId));
        assertStatus(r, 200);
        List<Long> out = new ArrayList<>();
        for (JsonNode i : body(r).path("items")) out.add(i.path("productId").isNull() ? 0L : i.path("productId").asLong());
        return out;
    }

    /** Each line row's transaction id (xmin): it changes only when the row is written. */
    private Map<Long, String> versions(long billId) {
        Map<Long, String> out = new LinkedHashMap<>();
        for (Map<String, Object> r : jdbc.queryForList("SELECT id, xmin::text AS v FROM bill_items WHERE bill_id = ? ORDER BY id", billId)) {
            out.put(((Number) r.get("id")).longValue(), (String) r.get("v"));
        }
        return out;
    }

    private long godown(String name) throws Exception {
        MvcResult r = call(owner, firmA, post("/api/v1/warehouses"), Map.of("name", name + " " + run + " " + seq()));
        assertStatus(r, 201);
        return body(r).path("id").asLong();
    }

    private BigDecimal in(long product, long godown) {
        return jdbc.queryForList("SELECT quantity FROM warehouse_stock WHERE product_id = ? AND warehouse_id = ?",
                BigDecimal.class, product, godown).stream().findFirst().orElse(BigDecimal.ZERO);
    }

    // ─────────────────────────────────────────────────────────────── tests ──

    @Test
    void anEdit_keepsTheLinesItStillHas_writesOnlyThoseThatChanged_insertsAndDeletesTheRest() throws Exception {
        long atta = product("Atta", 300, 20);
        long rice = product("Rice", 60, 20);
        long oil = product("Oil", 150, 10);
        long dal = product("Dal", 100, 10);
        JsonNode b = bill(item(atta, 5), item(rice, 3), typedIn("Rope", 2, 50), item(oil, 2));
        long id = b.path("id").asLong();
        long attaLine = line(b, atta), riceLine = line(b, rice), ropeLine = typedLine(b, "Rope"), oilLine = line(b, oil);
        Map<Long, String> before = versions(id);

        // Atta up to 6, Rice and the rope as they were, Oil taken off, Dal added.
        JsonNode e = edited(id, item(atta, 6), item(rice, 3), typedIn("Rope", 2, 50), item(dal, 2));
        assertThat(line(e, atta)).isEqualTo(attaLine);
        assertThat(line(e, rice)).isEqualTo(riceLine);
        assertThat(typedLine(e, "Rope")).isEqualTo(ropeLine);
        long dalLine = line(e, dal);
        assertThat(dalLine).isGreaterThan(oilLine);

        Map<Long, String> after = versions(id);
        assertThat(after.keySet()).containsExactly(attaLine, riceLine, ropeLine, dalLine);   // Oil's row is gone
        assertThat(after.get(riceLine)).isEqualTo(before.get(riceLine));   // unchanged: not written
        assertThat(after.get(ropeLine)).isEqualTo(before.get(ropeLine));
        assertThat(after.get(attaLine)).isNotEqualTo(before.get(attaLine));
        assertThat(jdbc.queryForObject("SELECT quantity FROM bill_items WHERE id = ?", BigDecimal.class, attaLine))
                .isEqualByComparingTo("6");

        // Stock moves by the difference only.
        assertThat(stock(atta)).isEqualTo(14);
        assertThat(stock(rice)).isEqualTo(17);
        assertThat(stock(oil)).isEqualTo(10);
        assertThat(stock(dal)).isEqualTo(8);
        assertThat(e.path("subtotal").decimalValue()).isEqualByComparingTo("2280");   // 1800 + 180 + 100 + 200
        assertThat(listed(id)).containsExactly(atta, rice, 0L, dal);

        // The same edit again changes nothing at all.
        after = versions(id);
        edited(id, item(atta, 6), item(rice, 3), typedIn("Rope", 2, 50), item(dal, 2));
        assertThat(versions(id)).isEqualTo(after);
        assertThat(stock(atta)).isEqualTo(14);
    }

    @Test
    void anEditThatMovesLines_listsThemInItsOrder() throws Exception {
        // A new firm's default is its Shop (4 Nov 2026), whose lines load with the bill and so keep their
        // rows: here the default is a godown, so the lines aren't loaded and can be written in the edit's order.
        assertStatus(call(owner, firmA, post("/api/v1/warehouses"), Map.of("name", "Main " + run + " " + seq(), "makeDefault", true)), 201);
        long atta = product("Atta", 300, 20);
        long rice = product("Rice", 60, 20);
        long oil = product("Oil", 150, 20);
        long id = bill(item(atta, 5), item(rice, 3)).path("id").asLong();

        // A line added before the ones the bill had, and the two swapped: listed as the edit has them.
        edited(id, item(oil, 1), item(rice, 3), item(atta, 5));
        assertThat(listed(id)).containsExactly(oil, rice, atta);
        assertThat(stock(atta)).isEqualTo(15);
        assertThat(stock(rice)).isEqualTo(17);
        assertThat(stock(oil)).isEqualTo(19);
    }

    @Test
    void aKeptLine_staysInTheGodownItWentOutFrom() throws Exception {
        long atta = product("Atta", 300, 20);
        long g1 = jdbc.queryForObject("SELECT id FROM warehouses WHERE shop_id = ? AND is_default", Long.class, firmA.getId());
        long g2 = godown("Godown 2");
        assertStatus(call(owner, firmA, post("/api/v1/inventory/transfer"), Map.of("fromWarehouseId", g1,
                "toWarehouseId", g2, "items", List.of(Map.of("productId", atta, "quantity", 15)))), 204);   // G1 5, G2 15

        // 8 is more than the default godown has: the line goes out of Godown 2.
        JsonNode b = bill(item(atta, 8));
        long id = b.path("id").asLong();
        long attaLine = line(b, atta);
        assertThat(in(atta, g2)).isEqualByComparingTo("7");

        // One more: the same row, still out of Godown 2 (it has 15 with this bill's 8 back), only 1 more taken.
        JsonNode e = edited(id, item(atta, 9));
        assertThat(line(e, atta)).isEqualTo(attaLine);
        assertThat(jdbc.queryForObject("SELECT warehouse_id FROM bill_items WHERE id = ?", Long.class, attaLine)).isEqualTo(g2);
        assertThat(in(atta, g2)).isEqualByComparingTo("6");
        assertThat(in(atta, g1)).isEqualByComparingTo("5");
    }
}
