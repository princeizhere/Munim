package com.server.astra;

import tools.jackson.databind.JsonNode;
import com.server.model.Customer;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MvcResult;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.SoftAssertions.assertSoftly;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * R2-1: a payment has no request id. PaymentService.addPayment (line 58), CustomerService.recordPayment
 * and SupplierService.recordPayment insert a payment and subtract it on every call; PaymentRequest,
 * CustomerPaymentRequest and SupplierPaymentRequest have no clientRequestId (Jackson drops one).
 * <p>
 * Scenario: the first save commits but its reply is lost; the same form is sent again.
 * Correct behaviour: the retry is recognised and the money is recorded once.
 */
class R2F1PaymentRetryTest extends R2TestBase {

    private Map<String, Object> payment(int amount, String requestId) {
        Map<String, Object> m = new HashMap<>();
        m.put("amount", amount);
        m.put("paymentMode", "CASH");
        m.put("clientRequestId", requestId); // what a retry-safe client would send; ignored today
        return m;
    }

    private BigDecimal customerDue(long id) {
        return jdbc.queryForObject("SELECT total_due FROM customers WHERE id = ?", BigDecimal.class, id);
    }

    @Test
    void retriedBillPaymentIsRecordedOnce() throws Exception {
        long rice = product(firmA, "Rice", 1000, 10);
        Customer c = newCustomer(firmA, "Retry");
        JsonNode bill = dueBill(firmA, c.getId(), rice, 1);           // Rs 1,000 due
        long billId = bill.path("id").asLong();
        Map<String, Object> pay = payment(100, "r2-1-bill-" + run);

        MvcResult first = call(owner, firmA, post("/api/v1/bills/" + billId + "/payments"), pay);   // reply "lost"
        MvcResult retry = call(owner, firmA, post("/api/v1/bills/" + billId + "/payments"), pay);   // same form again

        int rows = jdbc.queryForObject("SELECT count(*) FROM payments WHERE bill_id = ?", Integer.class, billId);
        BigDecimal billDue = jdbc.queryForObject("SELECT due_amount FROM bills WHERE id = ?", BigDecimal.class, billId);
        BigDecimal custDue = customerDue(c.getId());
        r2(1, "bill payment: first HTTP " + status(first) + " id=" + body(first).path("id")
                + ", retry HTTP " + status(retry) + " id=" + body(retry).path("id"));
        r2(1, "bill payment: observed payments=" + rows + " billDue=" + billDue + " customerDue=" + custDue
                + " | expected payments=1 billDue=900 customerDue=900 (only Rs 100 was collected)");

        assertSoftly(s -> {
            s.assertThat(rows).as("payment rows for one payment + its retry").isEqualTo(1);
            s.assertThat(billDue).as("bill due").isEqualByComparingTo("900");
            s.assertThat(custDue).as("customer due").isEqualByComparingTo("900");
        });
    }

    @Test
    void retriedCustomerAccountPaymentIsRecordedOnce() throws Exception {
        long rice = product(firmA, "Rice", 1000, 10);
        Customer c = newCustomer(firmA, "Account");
        dueBill(firmA, c.getId(), rice, 1);                             // Rs 1,000 due
        Map<String, Object> pay = payment(100, "r2-1-cust-" + run);

        MvcResult first = call(owner, firmA, post("/api/v1/customers/" + c.getId() + "/payments"), pay);
        MvcResult retry = call(owner, firmA, post("/api/v1/customers/" + c.getId() + "/payments"), pay);

        int rows = jdbc.queryForObject("SELECT count(*) FROM customer_payments WHERE customer_id = ?", Integer.class, c.getId());
        BigDecimal custDue = customerDue(c.getId());
        r2(1, "customer account payment: first HTTP " + status(first) + ", retry HTTP " + status(retry)
                + "; observed customer_payments=" + rows + " customerDue=" + custDue
                + " | expected 1 payment, due 900");

        assertSoftly(s -> {
            s.assertThat(rows).as("customer payments for one payment + its retry").isEqualTo(1);
            s.assertThat(custDue).as("customer due").isEqualByComparingTo("900");
        });
    }

    @Test
    void retriedSupplierAccountPaymentIsRecordedOnce() throws Exception {
        long rice = product(firmA, "Rice", 1000, 0);
        long supplier = supplier(firmA, "Rice Supplier");
        assertStatus(call(owner, firmA, post("/api/v1/purchases"), purchaseBody(supplier, rice, 10, 100)), 201); // Rs 1,000 due
        Map<String, Object> pay = payment(100, "r2-1-supp-" + run);

        MvcResult first = call(owner, firmA, post("/api/v1/suppliers/" + supplier + "/payments"), pay);
        MvcResult retry = call(owner, firmA, post("/api/v1/suppliers/" + supplier + "/payments"), pay);

        int rows = jdbc.queryForObject("SELECT count(*) FROM supplier_payments WHERE supplier_id = ?", Integer.class, supplier);
        BigDecimal due = supplierDue(supplier);
        r2(1, "supplier account payment: first HTTP " + status(first) + ", retry HTTP " + status(retry)
                + "; observed supplier_payments=" + rows + " supplierDue=" + due + " | expected 1 payment, due 900");

        assertSoftly(s -> {
            s.assertThat(rows).as("supplier payments for one payment + its retry").isEqualTo(1);
            s.assertThat(due).as("supplier due").isEqualByComparingTo("900");
        });
        assertThat(status(first)).isIn(200, 201);
    }
}
