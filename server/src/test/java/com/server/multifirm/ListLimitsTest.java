package com.server.multifirm;

import tools.jackson.databind.JsonNode;
import com.server.model.Customer;
import com.server.model.CustomerPayment;
import com.server.model.Payment;
import com.server.model.Product;
import com.server.model.Shop;
import com.server.model.Supplier;
import com.server.repository.CustomerPaymentRepository;
import com.server.repository.ProductRepository;
import com.server.repository.SupplierRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.MvcResult;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

/**
 * Lists and their limits (security review 30 Oct 2026):
 * <ul>
 *   <li>S-M14: no paged list gives more than 100 rows, whatever size is asked for; the Bill Ledger
 *       searches, filters and adds up on the server instead of loading every bill; a customer's last
 *       payment is picked in SQL;</li>
 *   <li>S-M15 and B-L13: an order has at most 200 lines, a merged line is held to the quantity cap,
 *       and a product at most 50 suppliers;</li>
 *   <li>S-L13: another firm's supplier gets the same answer as one that doesn't exist.</li>
 * </ul>
 */
class ListLimitsTest extends MultiFirmTestBase {

    @Autowired private ProductRepository products;
    @Autowired private SupplierRepository suppliers;
    @Autowired private CustomerPaymentRepository customerPayments;

    private static void assertStatus(MvcResult r, int expected) throws Exception {
        assertThat(r.getResponse().getStatus()).as(r.getResponse().getContentAsString()).isEqualTo(expected);
    }

    private Product product(Shop firm, String name, long price) {
        return products.save(Product.builder().name(name + " " + run).shop(firm)
                .sellingPrice(BigDecimal.valueOf(price)).costPrice(BigDecimal.valueOf(price - 1))
                .stockQuantity(BigDecimal.valueOf(1000)).unit("PC").build());
    }

    /** A bill in firm A as its owner; returns it. */
    private JsonNode bill(Long customerId, Product p, int quantity, long paid) throws Exception {
        Map<String, Object> body = new HashMap<>();
        body.put("customerId", customerId);
        body.put("items", List.of(Map.of("productId", p.getId(), "quantity", quantity)));
        body.put("paidAmount", paid);
        if (paid > 0) body.put("paymentMode", "CASH");
        MvcResult r = call(owner, firmA, post("/api/v1/bills"), body);
        assertStatus(r, 201);
        return body(r);
    }

    private JsonNode bills(Map<String, String> params) throws Exception {
        var req = get("/api/v1/bills");
        params.forEach(req::param);
        MvcResult r = call(owner, firmA, req);
        assertStatus(r, 200);
        return body(r);
    }

    // ─────────────────────────────────────────────────────────── S-M14 ──

    @Test
    void pageSizes_areCappedAt100_whateverIsAskedFor() throws Exception {
        List<Product> many = new ArrayList<>();
        for (int i = 0; i < 105; i++) {
            many.add(Product.builder().name(String.format("Item %03d %s", i, run)).shop(firmA)
                    .sellingPrice(BigDecimal.TEN).stockQuantity(BigDecimal.ONE).build());
        }
        products.saveAll(many);
        for (String url : List.of("/api/v1/products", "/api/v1/inventory")) {
            MvcResult r = call(owner, firmA, get(url).param("size", "5000"));
            assertStatus(r, 200);
            JsonNode page = body(r);
            assertThat(page.path("size").asInt()).as(url).isEqualTo(100);
            assertThat(page.path("content")).as(url).hasSize(100);
            assertThat(page.path("totalElements").asLong()).as(url).isGreaterThanOrEqualTo(105);
        }

        Product p = product(firmA, "Salt", 20);
        bill(customerA.getId(), p, 1, 20);
        assertThat(bills(Map.of("size", "5000")).path("size").asInt()).isEqualTo(100);
        // Nonsense sizes and pages are held to the limits, not refused.
        JsonNode odd = bills(Map.of("size", "0", "page", "-3"));
        assertThat(odd.path("size").asInt()).isEqualTo(1);
        assertThat(odd.path("number").asInt()).isZero();
    }

    @Test
    void theBillLedger_searchesFiltersAndAddsUpOnTheServer() throws Exception {
        Product p = product(firmA, "Sugar", 50);
        Customer ravi = customers.save(Customer.builder().name("Ravi Kirana " + run).shop(firmA).build());
        JsonNode owing = bill(ravi.getId(), p, 2, 0);           // 100 due
        JsonNode paid = bill(customerA.getId(), p, 1, 50);      // paid in full
        bill(null, p, 3, 150);                                  // walk-in, paid in full

        JsonNode byName = bills(Map.of("q", "RAVI kirana " + run));
        assertThat(byName.path("content")).hasSize(1);
        assertThat(byName.path("content").get(0).path("id").asLong()).isEqualTo(owing.path("id").asLong());
        JsonNode byNumber = bills(Map.of("q", paid.path("billNumber").asString()));
        assertThat(byNumber.path("content")).extracting(b -> b.path("id").asLong()).containsExactly(paid.path("id").asLong());
        JsonNode byCustomer = bills(Map.of("customerId", String.valueOf(customerA.getId())));
        assertThat(byCustomer.path("content")).extracting(b -> b.path("id").asLong()).containsExactly(paid.path("id").asLong());
        // Typed % and _ are themselves, not wildcards.
        assertThat(bills(Map.of("q", "%")).path("content")).isEmpty();
        assertThat(bills(Map.of()).path("totalElements").asLong()).isEqualTo(3);

        MvcResult s = call(owner, firmA, get("/api/v1/bills/summary"));
        assertStatus(s, 200);
        JsonNode summary = body(s);
        assertThat(summary.path("totalReceivables").decimalValue()).isEqualByComparingTo("100");
        assertThat(summary.path("outstandingBills").asLong()).isEqualTo(1);
        assertThat(summary.path("cancelledThisMonth").asLong()).isZero();
        assertThat(summary.path("avgSettlementDays").decimalValue()).isEqualByComparingTo("0");

        // A bill cancelled this month leaves the receivables and is counted as cancelled.
        assertStatus(call(owner, firmA, patch("/api/v1/bills/" + owing.path("id").asLong() + "/cancel")), 200);
        JsonNode after = body(call(owner, firmA, get("/api/v1/bills/summary")));
        assertThat(after.path("totalReceivables").decimalValue()).isEqualByComparingTo("0");
        assertThat(after.path("outstandingBills").asLong()).isZero();
        assertThat(after.path("cancelledThisMonth").asLong()).isEqualTo(1);

        // Another firm's figures are its own.
        assertThat(body(call(owner, firmB, get("/api/v1/bills/summary"))).path("totalReceivables").decimalValue())
                .isEqualByComparingTo("0");
    }

    @Test
    void aCustomersLastPayment_isTheLatestOne() throws Exception {
        Customer c = customers.save(Customer.builder().name("Payer " + run).shop(firmA).build());
        Instant now = Instant.now();
        for (int days : List.of(10, 1, 5)) {
            customerPayments.save(CustomerPayment.builder().customer(c).amount(BigDecimal.valueOf(100 + days))
                    .paymentMode(Payment.PaymentMode.CASH).receivedBy(owner)
                    .paidAt(now.minus(Duration.ofDays(days))).build());
        }
        MvcResult r = call(owner, firmA, get("/api/v1/customers"));
        assertStatus(r, 200);
        JsonNode list = body(r);
        JsonNode payer = null;
        for (JsonNode row : list.has("content") ? list.path("content") : list) {
            if (row.path("id").asLong() == c.getId()) payer = row;
        }
        assertThat(payer).isNotNull();
        assertThat(payer.path("lastPaymentAmount").decimalValue()).isEqualByComparingTo("101");
    }

    // ─────────────────────────────────────────────── S-M15, B-L13, S-L13 ──

}
