package com.server.multifirm;

import com.server.model.Customer;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

/**
 * The lists that grow with a firm's history, read a page at a time and searched on the server
 * (31 Oct 2026): the bill search (3 letters or more through trigram indexes, shorter as before),
 * Sales &amp; profit and Dues (figures over everything, one page of rows, Export asks for all), and
 * "All Plans". Each answers what the whole list did, a page of it at a time.
 */
class HeavyListsTest extends VerifyFixtures {

    private final String today = LocalDate.now(ZoneId.systemDefault()).toString();

    private long product(String name, long price) throws Exception {
        return product(firmA, name + " " + run + " " + seq(), price, 500, null);
    }

    /** A bill of the product, {@code paid} of it paid. */
    private long bill(Customer c, long product, int qty, long paid) throws Exception {
        Map<String, Object> req = new HashMap<>();
        req.put("customerId", c.getId());
        req.put("items", List.of(Map.of("productId", product, "quantity", qty)));
        req.put("paidAmount", paid);
        if (paid > 0) req.put("paymentMode", "CASH");
        MvcResult r = call(owner, firmA, post("/api/v1/bills"), req);
        assertStatus(r, 201);
        return body(r).path("id").asLong();
    }

    private JsonNode get(String url) throws Exception {
        MvcResult r = call(owner, firmA, GET(url));
        assertStatus(r, 200);
        return body(r);
    }

    /** The Bill Ledger's rows for {@code q} (sent as typed), with the other parameters in {@code url}. */
    private JsonNode search(String url, String q) throws Exception {
        MvcResult r = call(owner, firmA, GET(url).param("q", q));
        assertStatus(r, 200);
        return body(r);
    }

    private static List<Long> ids(JsonNode list) {
        List<Long> out = new ArrayList<>();
        for (JsonNode n : list) out.add(n.path("id").asLong());
        return out;
    }

    private static List<String> names(JsonNode list) {
        List<String> out = new ArrayList<>();
        for (JsonNode n : list) out.add(n.path("name").asString());
        return out;
    }

    // ───────────────────────────────────────────────────────────── bill search ──

    @Test
    void billSearch_findsNumbersAndCustomerNames_aPageAtATime_inItsOwnFirmOnly() throws Exception {
        long atta = product("Atta", 100);
        Customer zebra = newCustomer(firmA, "Zebra Traders " + run);
        Customer other = newCustomer(firmA, "Kumar Stores " + run);
        long z1 = bill(zebra, atta, 1, 0), z2 = bill(zebra, atta, 2, 0), k1 = bill(other, atta, 1, 0);
        // Another firm's customer of the same name is never found.
        newCustomer(firmB, "Zebra Traders " + run);
        String number = jdbc.queryForObject("SELECT bill_number FROM bills WHERE id = ?", String.class, k1);

        JsonNode found = search("/api/v1/bills?view=rows&size=50", "zebra traders " + run);
        assertThat(ids(found.path("content"))).containsExactly(z2, z1);          // newest first
        assertThat(found.path("totalElements").asLong()).isEqualTo(2);
        assertThat(found.path("content").get(0).path("customerName").asString()).isEqualTo(zebra.getName());

        // A bill number (or part of it), any capitals; with a customer, only theirs.
        assertThat(ids(get("/api/v1/bills?view=rows&q=" + number).path("content"))).containsExactly(k1);
        assertThat(get("/api/v1/bills?view=rows&q=" + number + "&customerId=" + zebra.getId()).path("totalElements").asLong()).isZero();
        assertThat(ids(get("/api/v1/bills?view=rows&q=ZEBRA&customerId=" + zebra.getId()).path("content"))).containsExactly(z2, z1);

        // A page at a time, and a page past the end still counts them.
        JsonNode first = search("/api/v1/bills?view=rows&size=1&page=0", "zebra traders " + run);
        assertThat(ids(first.path("content"))).containsExactly(z2);
        assertThat(first.path("totalPages").asInt()).isEqualTo(2);
        JsonNode past = search("/api/v1/bills?view=rows&size=1&page=5", "zebra traders " + run);
        assertThat(past.path("content").size()).isZero();
        assertThat(past.path("totalElements").asLong()).isEqualTo(2);

        // The whole bills too, and nothing for no match or a typed % (searched for as itself).
        assertThat(ids(search("/api/v1/bills?size=50", "zebra traders " + run).path("content"))).containsExactly(z2, z1);
        assertThat(get("/api/v1/bills?view=rows&q=zzqx" + run).path("totalElements").asLong()).isZero();
        assertThat(search("/api/v1/bills?view=rows", "%%%").path("totalElements").asLong()).isZero();
        assertThat(search("/api/v1/bills?view=rows", "zebra_traders").path("totalElements").asLong()).isZero();

        // Under 3 letters there's no trigram to look up: the same answer, the old way.
        assertThat(ids(get("/api/v1/bills?view=rows&size=100&q=ze&customerId=" + zebra.getId()).path("content"))).containsExactly(z2, z1);
    }

    // ──────────────────────────────────────────────────────────── sales report ──

    // ───────────────────────────────────────────────────────────── dues report ──

    // ───────────────────────────────────────────────────────────── All Plans ──

    @Test
    void allPlans_comeAPageAtATime_newestFirst_searchedOnTheServer() throws Exception {
        long atta = product("Atta", 100), rice = product("Rice", 50);
        List<Long> made = new ArrayList<>();
        for (long p : List.of(atta, rice, atta)) {
            MvcResult r = call(owner, firmA, post("/api/v1/purchase-plans"), Map.of("productId", p, "quantity", 4));
            assertStatus(r, 201);
            made.add(body(r).path("id").asLong());
        }
        assertStatus(call(owner, firmA, delete("/api/v1/purchase-plans/" + made.get(0))), 204);

        JsonNode page = get("/api/v1/purchase-plans?page=0&size=2");
        assertThat(ids(page.path("content"))).containsExactly(made.get(2), made.get(1));
        assertThat(page.path("totalElements").asLong()).isEqualTo(3);
        assertThat(ids(get("/api/v1/purchase-plans?page=1&size=2").path("content"))).containsExactly(made.get(0));
        JsonNode rice2 = get("/api/v1/purchase-plans?page=0&size=20&q=RICE");
        assertThat(ids(rice2.path("content"))).containsExactly(made.get(1));
        assertThat(rice2.path("content").get(0).path("productName").asString()).startsWith("Rice");
        // At most 100 a page, whatever is asked.
        assertThat(get("/api/v1/purchase-plans?page=0&size=1000").path("size").asInt()).isEqualTo(100);
        // Pending is the whole open list, as before; another firm's plans are never listed.
        assertThat(ids(get("/api/v1/purchase-plans?status=PENDING"))).containsExactly(made.get(2), made.get(1));
        MvcResult other = call(owner, firmB, GET("/api/v1/purchase-plans?page=0&size=20"));
        assertStatus(other, 200);
        assertThat(body(other).path("content").size()).isZero();
    }
}
