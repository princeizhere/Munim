package com.server.astra;

import com.server.model.FirmRole;
import com.server.model.User;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MvcResult;

import java.math.BigDecimal;
import java.util.*;
import java.util.concurrent.*;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * AS-5: PurchaseService.create writes stock, the purchase and the supplier due first, then
 * PurchasePlanService.markFulfilled silently skips plans that are no longer PENDING
 * (line 122). A purchase "fulfilling" an already fulfilled plan is accepted.
 * <p>
 * Correct behaviour: when a plan named in fulfillsPlanIds is no longer pending, the purchase
 * is refused (nothing written); stock and due go up once; the plan points at the first purchase.
 */
class Astra5StalePlanPurchaseTest extends AstraTestBase {

    private static final int ATTEMPTS = 5;

    private User manager() {
        User m = user("manager", User.Role.CASHIER, owner);
        member(firmA, m, FirmRole.MANAGER);
        return m;
    }

    private long plan(long product, long supplier) throws Exception {
        MvcResult r = call(owner, firmA, post("/api/v1/purchase-plans"),
                Map.of("productId", product, "quantity", 10, "supplierId", supplier));
        assertStatus(r, 201);
        return body(r).path("id").asLong();
    }

    private Map<String, Object> draft(long supplier, long product, long planId) {
        Map<String, Object> d = purchaseBody(supplier, product, 10, 100);
        d.put("fulfillsPlanIds", List.of(planId));
        return d;
    }

    private record Outcome(List<Integer> statuses, int purchases, int stockAdded, BigDecimal due, String plan) {
        boolean bad() {
            return statuses.stream().filter(s -> s == 201).count() != 1 || purchases != 1 || stockAdded != 10
                    || due.compareTo(new BigDecimal("1000")) != 0;
        }
    }

    private Outcome outcome(List<Integer> statuses, long supplier, long product, int stockBefore, long planId) {
        int purchases = jdbc.queryForObject("SELECT count(*) FROM purchases WHERE supplier_id = ?", Integer.class, supplier);
        Map<String, Object> plan = jdbc.queryForMap("SELECT status, fulfilled_purchase_id FROM purchase_plans WHERE id = ?", planId);
        return new Outcome(statuses, purchases, stock(product) - stockBefore, supplierDue(supplier),
                plan.get("status") + " by purchase " + plan.get("fulfilled_purchase_id"));
    }

    /** The finding's scenario: the second person submits their open draft after the first one's delivery is saved. */
    @Test
    void aStaleDraftCannotFulfilAPlanThatWasAlreadyFulfilled() throws Exception {
        User second = manager();
        long product = product(firmA, "Oil Tin", 900, 0);
        int reproduced = 0;
        List<String> lines = new ArrayList<>();
        for (int attempt = 1; attempt <= ATTEMPTS; attempt++) {
            long supplier = supplier(firmA, "Oil Supplier");
            long planId = plan(product, supplier);
            int before = stock(product);
            MvcResult first = call(owner, firmA, post("/api/v1/purchases"), draft(supplier, product, planId));
            MvcResult stale = call(second, firmA, post("/api/v1/purchases"), draft(supplier, product, planId));
            Outcome o = outcome(List.of(status(first), status(stale)), supplier, product, before, planId);
            if (o.bad()) reproduced++;
            lines.add("attempt " + attempt + ": statuses[first, stale]=" + o.statuses() + " purchases=" + o.purchases()
                    + " stockAdded=" + o.stockAdded() + " supplierDue=" + o.due() + " plan=" + o.plan()
                    + " (first purchase id " + body(first).path("id") + ")"
                    + (o.bad() ? "  <-- DUPLICATE (expected one 201, stock +10, due 1000)" : ""));
        }
        lines.forEach(l -> log("AS-5 stale draft", l));
        log("AS-5 stale draft", "reproduced in " + reproduced + "/" + ATTEMPTS);
        assertThat(reproduced).as("attempts where a fulfilled plan was bought again").isZero();
    }

    /**
     * Both drafts submitted at the same moment. The product row lock (StockService.lockProducts)
     * makes the second create wait for the first to commit, so this is the stale case again.
     */
    @Test
    void twoDraftsForTheSamePlanSubmittedTogetherRecordOnePurchase() throws Exception {
        User second = manager();
        long product = product(firmA, "Ghee Tin", 900, 0);
        int reproduced = 0;
        List<String> lines = new ArrayList<>();
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            for (int attempt = 1; attempt <= ATTEMPTS; attempt++) {
                long supplier = supplier(firmA, "Ghee Supplier");
                long planId = plan(product, supplier);
                int before = stock(product);
                CountDownLatch go = new CountDownLatch(1);
                Future<MvcResult> a = pool.submit(() -> { go.await(); return call(owner, firmA, post("/api/v1/purchases"), draft(supplier, product, planId)); });
                Future<MvcResult> b = pool.submit(() -> { go.await(); return call(second, firmA, post("/api/v1/purchases"), draft(supplier, product, planId)); });
                go.countDown();
                Outcome o = outcome(List.of(status(a.get(30, TimeUnit.SECONDS)), status(b.get(30, TimeUnit.SECONDS))),
                        supplier, product, before, planId);
                if (o.bad()) reproduced++;
                lines.add("attempt " + attempt + ": statuses=" + o.statuses() + " purchases=" + o.purchases()
                        + " stockAdded=" + o.stockAdded() + " supplierDue=" + o.due() + " plan=" + o.plan()
                        + (o.bad() ? "  <-- DUPLICATE" : ""));
            }
        } finally {
            pool.shutdown();
        }
        lines.forEach(l -> log("AS-5 together", l));
        log("AS-5 together", "reproduced in " + reproduced + "/" + ATTEMPTS);
        assertThat(reproduced).as("attempts where one plan produced two purchases").isZero();
    }
}
