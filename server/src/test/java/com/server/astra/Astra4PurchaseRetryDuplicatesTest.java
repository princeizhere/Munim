package com.server.astra;

import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MvcResult;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * AS-4: a purchase has no idempotency key. CreatePurchaseRequest has no clientRequestId
 * (bills do: CreateBillRequest.clientRequestId + unique index uk_bills_shop_client_request),
 * Jackson drops unknown fields, and PurchasesPage.handleSaveNewPurchase /
 * UpdateInventoryFromBillModal send none and re-enable Save after an error.
 * <p>
 * Scenario: the first save commits but its reply is lost; the same form is saved again.
 * Correct behaviour: one purchase, +10 stock, Rs 1,000 due (as for bills with the same id).
 */
class Astra4PurchaseRetryDuplicatesTest extends AstraTestBase {

    @Test
    void resendingTheSamePurchaseDoesNotRecordItTwice() throws Exception {
        long product = product(firmA, "Sugar", 50, 0);
        long supplier = supplier(firmA, "Sugar Supplier");
        Map<String, Object> draft = purchaseBody(supplier, product, 10, 100);
        // Even a bill-style request id is ignored: the field doesn't exist on purchases.
        draft.put("clientRequestId", "astra4-" + run);

        MvcResult first = call(owner, firmA, post("/api/v1/purchases"), draft);   // reply "lost"
        MvcResult retry = call(owner, firmA, post("/api/v1/purchases"), draft);   // Save pressed again

        List<Long> ids = jdbc.queryForList("SELECT id FROM purchases WHERE supplier_id = ? AND status = 'RECEIVED' ORDER BY id",
                Long.class, supplier);
        int stock = stock(product);
        BigDecimal due = supplierDue(supplier);
        log("AS-4", "first -> HTTP " + status(first) + " id=" + body(first).path("id") + " " + body(first).path("purchaseNumber")
                + "; retry -> HTTP " + status(retry) + " id=" + body(retry).path("id") + " " + body(retry).path("purchaseNumber"));
        log("AS-4", "purchases saved=" + ids.size() + " " + ids + " stock=" + stock + " supplierDue=" + due
                + " (expected 1 purchase, stock 10, due 1000)");

        // For comparison: the same double save of a bill with a clientRequestId.
        var customer = newCustomer(firmA, "Retry Cust");
        Map<String, Object> bill = Map.of("customerId", customer.getId(), "paidAmount", 0,
                "items", List.of(Map.of("productId", product, "quantity", 1)), "clientRequestId", "astra4-bill-" + run);
        MvcResult b1 = call(owner, firmA, post("/api/v1/bills"), bill);
        MvcResult b2 = call(owner, firmA, post("/api/v1/bills"), bill);
        log("AS-4", "bills with one clientRequestId: HTTP " + status(b1) + " id=" + body(b1).path("id")
                + ", HTTP " + status(b2) + " id=" + body(b2).path("id"));

        assertThat(ids).as("purchases recorded for one save + one retry").hasSize(1);
        assertThat(stock).isEqualTo(10);
        assertThat(due).isEqualByComparingTo("1000");
    }
}
