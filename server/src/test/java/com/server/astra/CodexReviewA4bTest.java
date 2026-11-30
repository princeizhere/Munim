package com.server.astra;

import com.server.model.Customer;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * Codex review of main (4 Nov), part 4-import-ai, UniversalImportService: opening balances matched
 * by mobile first, catalogue units checked before an update, and a Tally master's godowns kept
 * (an existing product's allocations, a new product's reviewed godown).
 */
class CodexReviewA4bTest extends AstraTestBase {

    private String read(String target, String file, String type, byte[] bytes) throws Exception {
        MvcResult r = upload(owner, firmA, "/api/v1/imports/read?target=" + target, file, type, bytes);
        assertStatus(r, 200);
        return body(r).path("uploadId").asString();
    }

    private JsonNode start(String id, Map<String, Object> request) throws Exception {
        MvcResult r = call(owner, firmA, post("/api/v1/imports/" + id + "/start"), request);
        log("A4b", "start -> HTTP " + status(r) + " " + r.getResponse().getContentAsString());
        assertStatus(r, 201);
        return body(r);
    }

    private long godown(String name) throws Exception {
        MvcResult r = call(owner, firmA, post("/api/v1/warehouses"), Map.of("name", name));
        assertStatus(r, 201);
        return body(r).path("id").asLong();
    }

    private static byte[] tally(String product, String... godownQty) {
        StringBuilder s = new StringBuilder("<ENVELOPE><BODY><IMPORTDATA><REQUESTDATA><TALLYMESSAGE>"
                + "<STOCKITEM NAME=\"" + product + "\">");
        for (int i = 0; i < godownQty.length; i += 2) {
            s.append("<BATCHALLOCATIONS.LIST><GODOWNNAME>").append(godownQty[i]).append("</GODOWNNAME>")
                    .append("<OPENINGBALANCE>").append(godownQty[i + 1]).append("</OPENINGBALANCE></BATCHALLOCATIONS.LIST>");
        }
        s.append("</STOCKITEM></TALLYMESSAGE></REQUESTDATA></IMPORTDATA></BODY></ENVELOPE>");
        return s.toString().getBytes(StandardCharsets.UTF_8);
    }

    private BigDecimal due(long customerId) {
        return jdbc.queryForObject("SELECT total_due FROM customers WHERE id = ?", BigDecimal.class, customerId);
    }

    /** [P1] Two Rameshes with different mobiles: the second one's balance goes to the second one. */
    @Test
    void a4b_1_balanceGoesToTheCustomerWithTheRowsMobile() throws Exception {
        String name = "Ramesh " + run;
        Customer first = customers.save(Customer.builder().name(name).phone("9876500001").city("Indore").shop(firmA).build());
        Customer second = customers.save(Customer.builder().name(name).phone("9876500002").city("Bhopal").shop(firmA).build());
        String id = read("CUSTOMERS", "parties.csv", "text/csv",
                ("Name,Mobile,City,Balance\n" + name + ",9876500002,Bhopal,500\n").getBytes(StandardCharsets.UTF_8));
        start(id, Map.of("alsoDues", true));
        log("A4b-1", "first due " + due(first.getId()) + ", second due " + due(second.getId()));
        assertThat(due(first.getId())).as("the other Ramesh is never charged").isEqualByComparingTo("0");
        assertThat(due(second.getId())).as("the Ramesh with the row's mobile").isEqualByComparingTo("500");
    }

    /** [P1] Sugar kept in KG: a row of 500 G never adds 500 KG, nor sets its per-KG price from a per-G one. */
    @Test
    void a4b_2_unitMismatchDoesNotUpdateTheProduct() throws Exception {
        String name = "Sugar " + run;
        long sugar = product(firmA, name, 45, 10, Map.of("unit", "KG", "mrp", 50));
        String id = read("PRODUCTS", "stock.csv", "text/csv",
                ("Item,Qty,Unit,Sale Price\n" + name + ",500,G,0.05\n").getBytes(StandardCharsets.UTF_8));
        JsonNode done = start(id, Map.of());
        BigDecimal price = jdbc.queryForObject("SELECT selling_price FROM products WHERE id = ?", BigDecimal.class, sugar);
        log("A4b-2", "stock " + stock(sugar) + ", price " + price + ", errors " + done.path("errors"));
        assertThat(stock(sugar)).as("500 G is not 500 KG").isEqualTo(10);
        assertThat(price).as("a per-gram price never replaces the per-KG one").isEqualByComparingTo("45");
        assertThat(done.path("errors").toString()).contains("unit");
    }

    /** [P1] An existing product's Tally allocations (10 in A, 20 in B) go to A and B, not to a godown "A, B". */
    @Test
    void a4b_4_existingProductKeepsTallyAllocations() throws Exception {
        String a = "Godown A " + run, b = "Godown B " + run;
        long ga = godown(a), gb = godown(b);
        String name = "Rice " + run;
        long rice = product(firmA, name, 60, 0);
        String id = read("PRODUCTS", "Master.xml", "text/xml", tally(name, a, "10", b, "20"));
        start(id, Map.of());
        Map<Long, Integer> by = stockByWarehouse(rice);
        Integer joined = jdbc.queryForList("SELECT id FROM warehouses WHERE shop_id = ? AND name = ?", Long.class,
                firmA.getId(), a + ", " + b).isEmpty() ? null : 1;
        log("A4b-4", "stock by godown " + by + " (A " + ga + ", B " + gb + "), joined godown made: " + (joined != null));
        assertThat(joined).as("no godown named 'A, B'").isNull();
        assertThat(by.get(ga)).as("10 in A").isEqualTo(10);
        assertThat(by.get(gb)).as("20 in B").isEqualTo(20);
    }

    /** [P2] A new Tally product whose godown was changed in the review goes to the godown picked. */
    @Test
    void a4b_5_newTallyProductGoesToReviewedGodown() throws Exception {
        String a = "Godown A " + run, b = "Godown B " + run;
        long ga = godown(a), gb = godown(b);
        String name = "Dal " + run;
        String id = read("PRODUCTS", "Master.xml", "text/xml", tally(name, a, "10"));
        Map<String, Object> request = new LinkedHashMap<>();
        request.put("godown", b);
        start(id, request);
        Long dal = jdbc.queryForObject("SELECT id FROM products WHERE shop_id = ? AND name = ?", Long.class, firmA.getId(), name);
        Map<Long, Integer> by = stockByWarehouse(dal);
        log("A4b-5", "stock by godown " + by + " (A " + ga + ", B " + gb + ")");
        assertThat(by.get(gb)).as("all 10 in the godown picked in the review").isEqualTo(10);
        assertThat(by.getOrDefault(ga, 0)).as("none left in the file's godown").isZero();
    }

    /**
     * F3 (second review, R3 P1a): a new Tally product in two godowns whose joined name is over 100
     * characters, left as shown in the review (sent in rowGodowns, cut to 100), keeps its own split.
     */
    @Test
    void f3_1a_longGodownNamesLeftAsShownKeepTheSplit() throws Exception {
        String a = "Godown A " + run + " " + "x".repeat(45), b = "Godown B " + run + " " + "y".repeat(45);
        long ga = godown(a), gb = godown(b);
        String name = "Chana " + run;
        String id = read("PRODUCTS", "Master.xml", "text/xml", tally(name, a, "10", b, "20"));
        Map<String, Object> request = new LinkedHashMap<>();
        request.put("rowGodowns", Map.of("0", a + ", " + b));
        request.put("pickedGodowns", java.util.List.of());
        start(id, request);
        Long chana = jdbc.queryForObject("SELECT id FROM products WHERE shop_id = ? AND name = ?", Long.class, firmA.getId(), name);
        Map<Long, Integer> by = stockByWarehouse(chana);
        log("F3-1a", "stock by godown " + by + " (A " + ga + ", B " + gb + ")");
        assertThat(by.get(ga)).as("10 in A").isEqualTo(10);
        assertThat(by.get(gb)).as("20 in B").isEqualTo(20);
    }

    /**
     * F3 (second review, R3 P1b): stock split main 10 / A 20 shows "A"; the owner picks A for the row
     * themselves: all 30 go to A.
     */
    @Test
    void f3_1b_explicitPickOfTheShownGodownMovesAllStock() throws Exception {
        String a = "Godown A " + run;
        long ga = godown(a);
        String name = "Moong " + run;
        String id = read("PRODUCTS", "Master.xml", "text/xml", tally(name, "Main Location", "10", a, "20"));
        Map<String, Object> request = new LinkedHashMap<>();
        request.put("rowGodowns", Map.of("0", a));
        request.put("pickedGodowns", java.util.List.of(0));
        start(id, request);
        Long moong = jdbc.queryForObject("SELECT id FROM products WHERE shop_id = ? AND name = ?", Long.class, firmA.getId(), name);
        Map<Long, Integer> by = stockByWarehouse(moong);
        log("F3-1b", "stock by godown " + by + " (A " + ga + ")");
        assertThat(by.get(ga)).as("all 30 in A, the godown picked").isEqualTo(30);
        assertThat(by.values().stream().mapToInt(Integer::intValue).sum()).as("nothing elsewhere").isEqualTo(30);
    }

    /**
     * G3 (third review, R3 P2): an older app sends "Godown for all rows" = A with no pickedGodowns; the
     * file's split main 10 / A 20 shows "A" too. The owner chose A, so all 30 go to A.
     */
    @Test
    void g3_2_olderAppsGodownForAllRowsIsAPick() throws Exception {
        String a = "Godown A " + run;
        long ga = godown(a);
        String name = "Urad " + run;
        String id = read("PRODUCTS", "Master.xml", "text/xml", tally(name, "Main Location", "10", a, "20"));
        Map<String, Object> request = new LinkedHashMap<>();
        request.put("godown", a);
        start(id, request);
        Long urad = jdbc.queryForObject("SELECT id FROM products WHERE shop_id = ? AND name = ?", Long.class, firmA.getId(), name);
        Map<Long, Integer> by = stockByWarehouse(urad);
        log("G3-2", "stock by godown " + by + " (A " + ga + ")");
        assertThat(by.get(ga)).as("all 30 in A, the godown picked for all rows").isEqualTo(30);
        assertThat(by.values().stream().mapToInt(Integer::intValue).sum()).as("nothing elsewhere").isEqualTo(30);
    }

    /**
     * G3 (third review, R3 P2): a new Tally product with 6 crore in A and 6 crore in B, all put in A by a
     * pick, is 12 crore in one godown: over the 10 crore limit, so it's rejected, never cut to 10 crore.
     */
    @Test
    void g3_3_combinedAllocationOverTheLimitIsRejected() throws Exception {
        String a = "Godown A " + run, b = "Godown B " + run;
        godown(a);
        godown(b);
        String name = "Masoor " + run;
        String id = read("PRODUCTS", "Master.xml", "text/xml", tally(name, a, "60000000", b, "60000000"));
        Map<String, Object> request = new LinkedHashMap<>();
        request.put("rowGodowns", Map.of("0", a));
        request.put("pickedGodowns", java.util.List.of(0));
        JsonNode started = start(id, request);
        Integer count = jdbc.queryForObject("SELECT COUNT(*) FROM products WHERE shop_id = ? AND name = ?", Integer.class,
                firmA.getId(), name);
        assertThat(count).as("the product isn't added with its stock cut to the limit").isZero();
        assertThat(started.path("errors").toString()).as("listed as an error").contains(name);
    }
}
