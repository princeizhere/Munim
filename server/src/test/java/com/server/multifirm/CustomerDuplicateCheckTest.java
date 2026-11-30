package com.server.multifirm;

import com.server.model.Customer;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MvcResult;

import java.math.BigDecimal;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

/**
 * A firm can't have two customers with the same phone number, or with the same name in the same
 * city (names and cities compared ignoring case and extra spaces). The check reads only the
 * customers that can clash (30 Oct 2026), so it must still find them however the phone or name is
 * written. Another firm's customers never clash. Recording a payment answers with the customer's
 * new total due, for the Customers page to show without reading the list again.
 */
class CustomerDuplicateCheckTest extends VerifyFixtures {

    private MvcResult create(String name, String phone, String city) throws Exception {
        Map<String, Object> req = new java.util.HashMap<>();
        req.put("name", name);
        if (phone != null) req.put("phone", phone);
        if (city != null) req.put("city", city);
        return call(owner, firmA, post("/api/v1/customers"), req);
    }

    private static String error(MvcResult r) throws Exception {
        return r.getResponse().getContentAsString();
    }

    @Test
    void samePhoneOrSameNameInTheSameCity_isRefused_howeverItIsWritten() throws Exception {
        String name = "Sharma Kirana " + run;
        MvcResult first = create(name, "98260 12345", "Indore");
        assertStatus(first, 201);
        long id = body(first).path("id").asLong();

        // The same mobile with +91, and an old customer stored with a 0 in front and spaces.
        MvcResult samePhone = create("Other " + run, "+91 98260-12345", null);
        assertStatus(samePhone, 400);
        assertThat(error(samePhone)).contains("already belongs to " + name);
        customers.save(Customer.builder().name("Old " + run).phone("0 77700 11122").shop(firmA).build());
        assertThat(error(create("Another " + run, "7770011122", null))).contains("already belongs to Old " + run);

        // The same name with other capitals and spaces, in the same city (any capitals and spaces).
        MvcResult sameName = create("  sharma   KIRANA " + run, null, " indore ");
        assertStatus(sameName, 400);
        assertThat(error(sameName)).contains("already exists");
        // A stored name with extra spaces (an import keeps them) still clashes.
        customers.save(Customer.builder().name("Gupta  Stores " + run).shop(firmA).build());
        assertStatus(create("gupta stores " + run, null, null), 400);

        // Another city, or another firm: no clash.
        assertStatus(create(name, null, "Ujjain"), 201);
        assertStatus(call(owner, firmB, post("/api/v1/customers"), Map.of("name", name, "phone", "9826012345", "city", "Indore")), 201);

        // Saving a customer with their own phone and name is no clash; taking another's phone is.
        assertStatus(call(owner, firmA, put("/api/v1/customers/" + id),
                Map.of("name", name, "phone", "9826012345", "city", "Indore")), 200);
        MvcResult taken = call(owner, firmA, put("/api/v1/customers/" + id),
                Map.of("name", name, "phone", "7770011122", "city", "Indore"));
        assertStatus(taken, 400);
        assertThat(error(taken)).contains("already belongs to Old " + run);
    }

    @Test
    void anEdit_keepsWhatTheCustomerOwes_andAPaymentAnswersTheNewDue() throws Exception {
        Customer c = customers.save(Customer.builder().name("Due " + run).totalDue(new BigDecimal("500.00")).shop(firmA).build());

        MvcResult edited = call(owner, firmA, put("/api/v1/customers/" + c.getId()), Map.of("name", "Due Renamed " + run));
        assertStatus(edited, 200);
        assertThat(body(edited).path("totalDue").decimalValue()).isEqualByComparingTo("500");
        assertStatus(call(owner, firmA, put("/api/v1/customers/999999999"), Map.of("name", "Nobody " + run)), 404);

        MvcResult paid = call(owner, firmA, post("/api/v1/customers/" + c.getId() + "/payments"),
                Map.of("amount", 120.5, "paymentMode", "CASH"));
        assertStatus(paid, 200);
        assertThat(body(paid).path("customerDue").decimalValue()).isEqualByComparingTo("379.50");
        assertThat(customers.findById(c.getId()).orElseThrow().getTotalDue()).isEqualByComparingTo("379.50");
    }
}
