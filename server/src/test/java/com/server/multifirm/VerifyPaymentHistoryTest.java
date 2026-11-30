package com.server.multifirm;

import tools.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MvcResult;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

/**
 * B2-3: CustomerService.getPaymentHistory / SupplierService.getPaymentHistory are not
 * transactional (open-in-view is off) and read the lazy receivedBy / paidBy user.
 * Correct behaviour: once a payment exists, the history loads (200) and shows it.
 */
class VerifyPaymentHistoryTest extends VerifyFixtures {

    @Test
    void customerPaymentHistoryLoadsAfterAPaymentIsRecorded() throws Exception {
        long product = product(firmA, "History Item", 100, 100, null);
        dueBill(firmA, customerA.getId(), product, 5); // Rs 500 due
        MvcResult empty = call(owner, firmA, get("/api/v1/customers/" + customerA.getId() + "/payments"));
        assertStatus(empty, 200); // control: no payments yet, nothing lazy to read

        assertStatus(call(owner, firmA, post("/api/v1/customers/" + customerA.getId() + "/payments"),
                Map.of("amount", 200, "paymentMode", "CASH")), 200);
        MvcResult history = call(owner, firmA, get("/api/v1/customers/" + customerA.getId() + "/payments"));
        System.out.println("[VERIFY B2-3 customer] before payment -> " + empty.getResponse().getStatus() + " "
                + empty.getResponse().getContentAsString() + " | after payment -> " + history.getResponse().getStatus()
                + " " + history.getResponse().getContentAsString());
        assertStatus(history, 200);
        JsonNode list = body(history);
        assertThat(list).hasSize(1);
        assertThat(list.get(0).path("receivedByName").asString()).isEqualTo(owner.getName());
    }

    @Test
    void supplierPaymentHistoryLoadsAfterAPaymentIsRecorded() throws Exception {
        long product = product(firmA, "Supplier History Item", 100, 0, null);
        long supplier = supplier(firmA, "History Supplier");
        duePurchase(firmA, supplier, product, 5, 100); // Rs 500 due to the supplier
        MvcResult empty = call(owner, firmA, get("/api/v1/suppliers/" + supplier + "/payments"));
        assertStatus(empty, 200);

        assertStatus(call(owner, firmA, post("/api/v1/suppliers/" + supplier + "/payments"),
                Map.of("amount", 200, "paymentMode", "CASH")), 200);
        MvcResult history = call(owner, firmA, get("/api/v1/suppliers/" + supplier + "/payments"));
        System.out.println("[VERIFY B2-3 supplier] before payment -> " + empty.getResponse().getStatus() + " "
                + empty.getResponse().getContentAsString() + " | after payment -> " + history.getResponse().getStatus()
                + " " + history.getResponse().getContentAsString());
        assertStatus(history, 200);
        JsonNode list = body(history);
        assertThat(list).hasSize(1);
        assertThat(list.get(0).path("paidByName").asString()).isEqualTo(owner.getName());
    }
}
