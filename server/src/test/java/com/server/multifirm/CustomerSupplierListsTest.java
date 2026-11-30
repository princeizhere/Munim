package com.server.multifirm;

import com.server.model.Customer;
import com.server.model.CustomerPayment;
import com.server.model.Payment;
import com.server.model.Supplier;
import com.server.repository.CustomerPaymentRepository;
import com.server.repository.SupplierRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

/**
 * Customers and suppliers a page at a time, searched on the server (31 Oct 2026): the Customers and
 * Suppliers pages, Take Order and every picker read one page, A to Z, never a firm's whole list.
 * A search finds a customer's name, city or phone however it's typed (capitals, spaces, +91, Hindi
 * in Devanagari for a name in English letters); the page's figures and cities follow the search;
 * another firm's customers never show. A supplier payment answers the supplier, for the page's row.
 */
class CustomerSupplierListsTest extends VerifyFixtures {

    @Autowired private CustomerPaymentRepository customerPayments;
    @Autowired private SupplierRepository suppliers;

    private Customer customer(String name, String phone, String city, String due) {
        return customers.save(Customer.builder().name(name).phone(phone).city(city)
                .totalDue(new BigDecimal(due)).shop(firmA).build());
    }

    /** GET {@code path} with these parameters (name, value, ...), as the app sends them. */
    private JsonNode page(String path, String... params) throws Exception {
        var req = get(path);
        for (int i = 0; i < params.length; i += 2) req.param(params[i], params[i + 1]);
        MvcResult r = call(owner, firmA, req);
        assertStatus(r, 200);
        return body(r);
    }

    private static List<String> names(JsonNode rows) {
        List<String> out = new ArrayList<>();
        for (JsonNode row : rows.has("content") ? rows.path("content") : rows) out.add(row.path("name").asString());
        return out;
    }

    @Test
    void theCustomersPage_readsOnePageAToZ_andSearchesOnTheServer() throws Exception {
        // customerA ("Cust A <run>") is the firm's too; another firm's customer never shows.
        Customer ramesh = customer("Ramesh Traders " + run, "9826012345", "Indore", "500.00");
        customer("anil kirana " + run, "7770011122", "  indore ", "0");
        customer("Mohan Stores " + run, null, "Ujjain", "250.50");
        customer("Zed 100% Mart " + run, null, null, "0");
        customers.save(Customer.builder().name("Ramesh Other Firm " + run).city("Indore").shop(firmB).build());
        customerPayments.save(CustomerPayment.builder().customer(ramesh).amount(new BigDecimal("75"))
                .paymentMode(Payment.PaymentMode.CASH).receivedBy(owner).paidAt(Instant.now().minus(Duration.ofDays(2))).build());

        // A to Z (any capitals), two a page: page 0 and its count, the next page, a page past the end.
        JsonNode first = page("/api/v1/customers?page=0&size=2");
        assertThat(names(first)).containsExactly("anil kirana " + run, "Cust A " + run);
        assertThat(first.path("totalElements").asLong()).isEqualTo(5);
        assertThat(first.path("totalPages").asLong()).isEqualTo(3);
        assertThat(names(page("/api/v1/customers?page=1&size=2"))).containsExactly("Mohan Stores " + run, "Ramesh Traders " + run);
        JsonNode past = page("/api/v1/customers?page=9&size=2");
        assertThat(names(past)).isEmpty();
        assertThat(past.path("totalElements").asLong()).isEqualTo(5);
        // At most 100 a page, whatever is asked.
        assertThat(page("/api/v1/customers?size=5000").path("size").asLong()).isEqualTo(100);

        // Each row has its last payment.
        JsonNode r = page("/api/v1/customers?q=ramesh").path("content").get(0);
        assertThat(r.path("lastPaymentAmount").decimalValue()).isEqualByComparingTo("75");
        assertThat(r.path("totalDue").decimalValue()).isEqualByComparingTo("500");

        // Name any capitals and spaces; city; phone digits however written; Hindi in Devanagari.
        assertThat(names(page("/api/v1/customers", "q", "  RAMESH   traders "))).containsExactly("Ramesh Traders " + run);
        assertThat(names(page("/api/v1/customers?q=ujjain"))).containsExactly("Mohan Stores " + run);
        assertThat(names(page("/api/v1/customers", "q", "+91 98260-12345"))).containsExactly("Ramesh Traders " + run);
        assertThat(names(page("/api/v1/customers?q=11122"))).containsExactly("anil kirana " + run);
        assertThat(names(page("/api/v1/customers", "q", "रमेश"))).containsExactly("Ramesh Traders " + run);
        // A typed % is itself, not "anything".
        assertThat(names(page("/api/v1/customers", "q", "100%"))).containsExactly("Zed 100% Mart " + run);
        assertThat(names(page("/api/v1/customers", "q", "%"))).containsExactly("Zed 100% Mart " + run);

        // The City filter: case and extra spaces don't count; with a search too.
        assertThat(names(page("/api/v1/customers", "city", "INDORE "))).containsExactly("anil kirana " + run, "Ramesh Traders " + run);
        assertThat(names(page("/api/v1/customers?city=indore&q=anil"))).containsExactly("anil kirana " + run);

        // The figures over every customer, or those a search finds (the city doesn't narrow them).
        JsonNode all = page("/api/v1/customers/summary");
        assertThat(all.path("customers").asLong()).isEqualTo(5);
        assertThat(all.path("withDues").asLong()).isEqualTo(2);
        assertThat(all.path("totalDue").decimalValue()).isEqualByComparingTo("750.50");
        JsonNode found = page("/api/v1/customers/summary?q=ramesh");
        assertThat(found.path("customers").asLong()).isEqualTo(1);
        assertThat(found.path("totalDue").decimalValue()).isEqualByComparingTo("500");

        // The City filter's cities: each spelling once (the page tells "Indore" and "indore" apart as one).
        List<String> cities = new ArrayList<>();
        page("/api/v1/customers/cities").forEach(c -> cities.add(c.asString()));
        assertThat(cities).containsExactlyInAnyOrder("indore", "Indore", "Ujjain");
        List<String> searched = new ArrayList<>();
        page("/api/v1/customers/cities?q=mohan").forEach(c -> searched.add(c.asString()));
        assertThat(searched).containsExactly("Ujjain");
    }

    @Test
    void aPickerBeforeTyping_showsTheLastBilledCustomersFirst_thenAToZ() throws Exception {
        Customer zara = customer("Zara " + run, null, null, "0");
        Customer yash = customer("Yash " + run, null, null, "0");
        customer("Abhay " + run, null, null, "0");
        long rice = product(firmA, "Rice", 40, 100, null);
        long older = bill(yash.getId(), rice);
        bill(zara.getId(), rice);
        jdbc.update("UPDATE bills SET created_at = ? WHERE id = ?", Timestamp.from(Instant.now().minus(Duration.ofDays(1))), older);

        assertThat(names(page("/api/v1/customers/recent?size=4")))
                .containsExactly("Zara " + run, "Yash " + run, "Abhay " + run, "Cust A " + run);
        assertThat(names(page("/api/v1/customers/recent?size=1"))).containsExactly("Zara " + run);
    }

    private long bill(long customerId, long product) throws Exception {
        Map<String, Object> req = new HashMap<>();
        req.put("customerId", customerId);
        req.put("items", List.of(Map.of("productId", product, "quantity", 1)));
        req.put("paidAmount", 40);
        req.put("paymentMode", "CASH");
        MvcResult r = call(owner, firmA, post("/api/v1/bills"), req);
        assertStatus(r, 201);
        return body(r).path("id").asLong();
    }

    @Test
    void theSuppliersPage_readsOnePageAToZ_andSearchesNameCompanyGstinAndPhone() throws Exception {
        Supplier bansal = suppliers.save(Supplier.builder().name("Bansal Foods " + run).company("Bansal Group").gstin("23ABCDE1234F1Z5")
                .phone("9111122233").totalDue(new BigDecimal("1000")).shop(firmA).build());
        suppliers.save(Supplier.builder().name("agarwal oil " + run).totalDue(BigDecimal.ZERO).shop(firmA).build());
        suppliers.save(Supplier.builder().name("Bansal Other Firm " + run).shop(firmB).build());

        JsonNode first = page("/api/v1/suppliers?page=0&size=1");
        assertThat(names(first)).containsExactly("agarwal oil " + run);
        assertThat(first.path("totalElements").asLong()).isEqualTo(2);
        assertThat(names(page("/api/v1/suppliers", "q", "bansal GROUP"))).containsExactly("Bansal Foods " + run);
        assertThat(names(page("/api/v1/suppliers?q=abcde1234"))).containsExactly("Bansal Foods " + run);
        assertThat(names(page("/api/v1/suppliers", "q", "91111 22233"))).containsExactly("Bansal Foods " + run);
        assertThat(names(page("/api/v1/suppliers?q=nobody"))).isEmpty();

        JsonNode summary = page("/api/v1/suppliers/summary");
        assertThat(summary.path("suppliers").asLong()).isEqualTo(2);
        assertThat(summary.path("withDues").asLong()).isEqualTo(1);
        assertThat(summary.path("totalDue").decimalValue()).isEqualByComparingTo("1000");

        // A payment answers the supplier as the page lists them, for its row to change in place.
        MvcResult paid = call(owner, firmA, post("/api/v1/suppliers/" + bansal.getId() + "/payments"),
                Map.of("amount", 100, "paymentMode", "CASH"));
        assertStatus(paid, 200);
        assertThat(body(paid).path("totalDue").decimalValue()).isEqualByComparingTo("900");
        assertThat(body(paid).path("lastPaymentAmount").decimalValue()).isEqualByComparingTo("100");
    }
}
