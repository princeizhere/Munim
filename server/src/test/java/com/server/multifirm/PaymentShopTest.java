package com.server.multifirm;

import tools.jackson.databind.JsonNode;
import com.server.model.Customer;
import com.server.util.BusinessZone;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * Payments know their firm (payments.shop_id, 31 Oct 2026). Every way a payment is saved sets it (at
 * billing, on the bill, a customer's lump sum); a row saved without it (an older server during a
 * deploy, SQL by hand) gets it from its bill (data.sql's trigger).
 */
class PaymentShopTest extends VerifyFixtures {

    private Long shopOf(long paymentId) {
        return jdbc.queryForObject("SELECT shop_id FROM payments WHERE id = ?", Long.class, paymentId);
    }

    private List<Long> paymentsOf(long billId) {
        return jdbc.queryForList("SELECT id FROM payments WHERE bill_id = ? ORDER BY id", Long.class, billId);
    }

    @Test
    void everyPayment_isSavedWithItsBillsFirm() throws Exception {
        Customer c = newCustomer(firmA, "Shop id " + seq());
        long product = product(firmA, "Shop id item " + seq(), 1000, 20, null);

        // Paid at billing.
        JsonNode atBilling = body(call(owner, firmA, post("/api/v1/bills"), Map.of(
                "customerId", c.getId(), "items", List.of(Map.of("productId", product, "quantity", 1)),
                "paidAmount", 400, "paymentMode", "CASH")));
        long billed = atBilling.path("id").asLong();
        // On the bill afterwards.
        long later = dueBill(firmA, c.getId(), product, 1).path("id").asLong();
        assertStatus(call(owner, firmA, post("/api/v1/bills/" + later + "/payments"),
                Map.of("amount", 300, "paymentMode", "UPI")), 201);
        // A lump sum on the Customers page, spread over the bills it pays.
        long lump = dueBill(firmA, c.getId(), product, 1).path("id").asLong();
        assertStatus(call(owner, firmA, post("/api/v1/customers/" + c.getId() + "/payments"),
                Map.of("amount", 2000, "paymentMode", "CASH", "allocation", "LUMP_SUM")), 200);

        for (long bill : List.of(billed, later, lump)) {
            assertThat(paymentsOf(bill)).isNotEmpty();
            for (long p : paymentsOf(bill)) assertThat(shopOf(p)).isEqualTo(firmA.getId());
        }
    }

    @Test
    void aPaymentSavedWithoutItsFirm_getsItFromItsBill() throws Exception {
        long bill = dueBill(firmB, customerB.getId(), product(firmB, "Trigger item " + seq(), 500, 5, null), 1)
                .path("id").asLong();
        Long id = jdbc.queryForObject("INSERT INTO payments (bill_id, amount, payment_mode, received_by, paid_at)"
                + " VALUES (?, 100, 'CASH', ?, now()) RETURNING id", Long.class, bill, owner.getId());
        assertThat(shopOf(id)).isEqualTo(firmB.getId());
    }

}
