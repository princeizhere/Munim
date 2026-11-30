package com.server.multifirm;

import tools.jackson.databind.JsonNode;
import com.server.model.Customer;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.*;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;

/**
 * B2-2: BillService.cancel (and PurchaseService.cancel) read the document without a lock
 * and check its status before taking any lock. Two cancels of the same document at the
 * same moment can both pass the check. Correct behaviour: exactly one succeeds, and stock
 * and the due are reversed once.
 */
class VerifyDoubleCancelTest extends VerifyFixtures {

    private static final int ATTEMPTS = 10;

    /** Both requests start together; returns their two statuses. */
    private List<Integer> twoAtOnce(String url) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            CountDownLatch go = new CountDownLatch(1);
            List<Future<Integer>> results = new ArrayList<>();
            for (int i = 0; i < 2; i++) {
                results.add(pool.submit(() -> {
                    go.await();
                    return call(owner, firmA, patch(url)).getResponse().getStatus();
                }));
            }
            go.countDown();
            List<Integer> statuses = new ArrayList<>();
            for (Future<Integer> f : results) statuses.add(f.get(30, TimeUnit.SECONDS));
            return statuses;
        } finally {
            pool.shutdown();
        }
    }

    @Test
    void cancellingTheSameBillTwiceAtOnceRestoresStockAndDueOnlyOnce() throws Exception {
        int reproduced = 0;
        List<String> log = new ArrayList<>();
        for (int attempt = 1; attempt <= ATTEMPTS; attempt++) {
            long product = product(firmA, "Cancel Race", 100, 100, null);
            Customer customer = newCustomer(firmA, "Cancel Race Cust");
            JsonNode bill = dueBill(firmA, customer.getId(), product, 10); // 10 x Rs 100, all due
            assertThat(stock(product)).isEqualTo(90);
            assertThat(customerDue(customer.getId())).isEqualByComparingTo("1000");

            List<Integer> statuses = twoAtOnce("/api/v1/bills/" + bill.path("id").asLong() + "/cancel");

            int stock = stock(product);
            int whStock = warehouseStock(product);
            BigDecimal due = customerDue(customer.getId());
            boolean bad = statuses.stream().filter(s -> s == 200).count() != 1 || stock != 100 || whStock != 100
                    || due.compareTo(BigDecimal.ZERO) != 0;
            if (bad) reproduced++;
            log.add("attempt " + attempt + ": statuses=" + statuses + " stock=" + stock + " warehouseStock=" + whStock
                    + " customerDue=" + due + (bad ? "  <-- WRONG (expected one 200, stock 100, due 0)" : ""));
        }
        log.forEach(l -> System.out.println("[VERIFY B2-2 bill] " + l));
        System.out.println("[VERIFY B2-2 bill] reproduced in " + reproduced + "/" + ATTEMPTS + " attempts");
        assertThat(reproduced).as("attempts where a double cancel reversed stock/due twice").isZero();
    }

    @Test
    void cancellingTheSamePurchaseTwiceAtOnceRemovesStockAndSupplierDueOnlyOnce() throws Exception {
        int reproduced = 0;
        List<String> log = new ArrayList<>();
        for (int attempt = 1; attempt <= ATTEMPTS; attempt++) {
            long product = product(firmA, "Purchase Race", 50, 100, null);
            long supplier = supplier(firmA, "Purchase Race Supplier");
            // Two purchases of 10 x Rs 100, all due: supplier due 2000, stock 120.
            JsonNode purchase = duePurchase(firmA, supplier, product, 10, 100);
            duePurchase(firmA, supplier, product, 10, 100);
            assertThat(stock(product)).isEqualTo(120);
            assertThat(supplierDue(supplier)).isEqualByComparingTo("2000");

            List<Integer> statuses = twoAtOnce("/api/v1/purchases/" + purchase.path("id").asLong() + "/cancel");

            int stock = stock(product);
            BigDecimal due = supplierDue(supplier);
            boolean bad = statuses.stream().filter(s -> s == 200).count() != 1 || stock != 110
                    || due.compareTo(new BigDecimal("1000")) != 0;
            if (bad) reproduced++;
            log.add("attempt " + attempt + ": statuses=" + statuses + " stock=" + stock + " supplierDue=" + due
                    + (bad ? "  <-- WRONG (expected one 200, stock 110, due 1000)" : ""));
        }
        log.forEach(l -> System.out.println("[VERIFY B2-2 purchase] " + l));
        System.out.println("[VERIFY B2-2 purchase] reproduced in " + reproduced + "/" + ATTEMPTS + " attempts");
        assertThat(reproduced).as("attempts where a double cancel reversed stock/due twice").isZero();
    }
}
