package com.server.multifirm;

import tools.jackson.databind.JsonNode;
import com.server.model.Customer;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.*;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

/**
 * B2-4: SaleReturnService.create and BillService.cancel/update/delete rewrite
 * customer.totalDue from a value read without a row lock, while PaymentService locks it.
 * A return (or cancel) on bill X and a payment on bill Y of the same customer, committed
 * together, can lose one of the two changes.
 * <p>
 * Correct behaviour: the customer's balance always equals what their active bills still
 * have due. Each attempt uses a fresh customer with two bills of Rs 1,000 due each.
 */
class VerifyDueLostUpdateTest extends VerifyFixtures {

    private static final int ATTEMPTS = 20;

    private record Outcome(List<Integer> statuses, BigDecimal due, BigDecimal billsDue) {
        boolean lost() {
            return due.compareTo(billsDue) != 0;
        }
    }

    /** Starts both requests together; the second is held back {@code delayMs} to sweep the window. */
    private List<Integer> together(MockHttpServletRequestBuilder first, Object firstBody,
                                   MockHttpServletRequestBuilder second, Object secondBody, int delayMs) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            CountDownLatch go = new CountDownLatch(1);
            Future<Integer> a = pool.submit(() -> {
                go.await();
                return (firstBody == null ? call(owner, firmA, first) : call(owner, firmA, first, firstBody))
                        .getResponse().getStatus();
            });
            Future<Integer> b = pool.submit(() -> {
                go.await();
                if (delayMs > 0) Thread.sleep(delayMs);
                return call(owner, firmA, second, secondBody).getResponse().getStatus();
            });
            go.countDown();
            return List.of(a.get(30, TimeUnit.SECONDS), b.get(30, TimeUnit.SECONDS));
        } finally {
            pool.shutdown();
        }
    }

    @Test
    void saleReturnAndAPaymentOnAnotherBillAtOnceKeepTheCustomersDueRight() throws Exception {
        long product = product(firmA, "Return Race", 100, 100_000, null);
        int lost = 0;
        List<String> log = new ArrayList<>();
        for (int attempt = 1; attempt <= ATTEMPTS; attempt++) {
            Customer c = newCustomer(firmA, "Return Race Cust");
            JsonNode billX = dueBill(firmA, c.getId(), product, 10);
            JsonNode billY = dueBill(firmA, c.getId(), product, 10);
            assertThat(customerDue(c.getId())).isEqualByComparingTo("2000");
            long itemX = billX.path("items").get(0).path("id").asLong();

            int delay = (attempt - 1) % 5 * 2; // 0, 2, 4, 6, 8 ms
            List<Integer> statuses = together(
                    post("/api/v1/bills/" + billX.path("id").asLong() + "/returns"),
                    Map.of("items", List.of(Map.of("billItemId", itemX, "quantity", 5)), "restock", true),
                    post("/api/v1/bills/" + billY.path("id").asLong() + "/payments"),
                    Map.of("amount", 500, "paymentMode", "CASH"), delay);
            assertThat(statuses).as("return, payment").containsExactly(201, 201);

            Outcome o = new Outcome(statuses, customerDue(c.getId()), activeBillsDue(c.getId()));
            if (o.lost()) lost++;
            log.add("attempt " + attempt + " (payment +" + delay + "ms): statuses=" + statuses + " customerDue=" + o.due()
                    + " activeBillsDue=" + o.billsDue() + (o.lost() ? "  <-- LOST UPDATE (expected 1000)" : ""));
        }
        log.forEach(l -> System.out.println("[VERIFY B2-4 return+payment] " + l));
        System.out.println("[VERIFY B2-4 return+payment] reproduced in " + lost + "/" + ATTEMPTS + " attempts");
        assertThat(lost).as("attempts where the customer's due lost an update").isZero();
    }

    @Test
    void billCancelAndAPaymentOnAnotherBillAtOnceKeepTheCustomersDueRight() throws Exception {
        long product = product(firmA, "Cancel Pay Race", 100, 100_000, null);
        int lost = 0;
        List<String> log = new ArrayList<>();
        for (int attempt = 1; attempt <= ATTEMPTS; attempt++) {
            Customer c = newCustomer(firmA, "Cancel Pay Cust");
            JsonNode billX = dueBill(firmA, c.getId(), product, 10);
            JsonNode billY = dueBill(firmA, c.getId(), product, 10);

            int delay = (attempt - 1) % 5 * 2;
            List<Integer> statuses = together(
                    patch("/api/v1/bills/" + billX.path("id").asLong() + "/cancel"), null,
                    post("/api/v1/bills/" + billY.path("id").asLong() + "/payments"),
                    Map.of("amount", 500, "paymentMode", "CASH"), delay);
            assertThat(statuses).as("cancel, payment").containsExactly(200, 201);

            Outcome o = new Outcome(statuses, customerDue(c.getId()), activeBillsDue(c.getId()));
            if (o.lost()) lost++;
            log.add("attempt " + attempt + " (payment +" + delay + "ms): statuses=" + statuses + " customerDue=" + o.due()
                    + " activeBillsDue=" + o.billsDue() + (o.lost() ? "  <-- LOST UPDATE (expected 500)" : ""));
        }
        log.forEach(l -> System.out.println("[VERIFY B2-4 cancel+payment] " + l));
        System.out.println("[VERIFY B2-4 cancel+payment] reproduced in " + lost + "/" + ATTEMPTS + " attempts");
        assertThat(lost).as("attempts where the customer's due lost an update").isZero();
    }
}
