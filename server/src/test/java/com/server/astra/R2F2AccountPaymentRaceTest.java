package com.server.astra;

import com.server.model.Customer;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MvcResult;

import java.math.BigDecimal;
import java.sql.Connection;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.*;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * R2-2: CustomerService.recordPayment (lines 105-107) selects the customer's open bills, and only
 * then locks the customer. A bill being saved at that moment isn't visible to that select (not
 * committed), but its due is on the customer by the time the payment gets the customer lock. The
 * payment passes the "not more than the total due" check, allocates only to the bills it listed, and
 * still takes the whole amount off the customer (line 140). SupplierService.recordPayment
 * (lines 91-119) is the same with purchases.
 * <p>
 * Three ways of running the race, each repeated:
 * <ul>
 *   <li><b>exact</b> (the finding's scenario: no earlier bills). The test holds the customer row lock;
 *   the new credit bill inserts its row and waits at its customer lock (BillService line 244); the
 *   payment selects open bills (finds none) and waits at the same lock; the test lets go. Which of
 *   the two Postgres wakes first isn't controllable (the bill already holds a KEY SHARE on the
 *   customer from its foreign-key check, so it doesn't queue for the tuple lock), so this only
 *   reproduces when the bill wins.</li>
 *   <li><b>forced</b> (deterministic). The customer has an older open bill of Rs 50, whose row the
 *   test holds. The payment of Rs 150 starts its open-bills SELECT (snapshot taken) and waits on that
 *   row; the new Rs 100 credit bill is then saved and commits; the test lets go. The payment's list
 *   is the old bill only, while the customer it then locks owes 150.</li>
 *   <li><b>unforced</b>: both just start together (exact scenario).</li>
 * </ul>
 * Correct behaviour: the customer's (supplier's) balance always equals what its bills (purchases)
 * still show as due.
 */
class R2F2AccountPaymentRaceTest extends R2TestBase {

    private static final int EXACT = 10;
    private static final int FORCED = 5;
    private static final int UNFORCED = 20;

    private enum Mode { EXACT, FORCED, UNFORCED }

    private record Outcome(int docStatus, int payStatus, BigDecimal balance, BigDecimal docsDue) {
        boolean broken() {
            return balance.compareTo(docsDue) != 0;
        }
    }

    private Outcome customerRound(long product, long oldProduct, Mode mode, ExecutorService pool) throws Exception {
        Customer c = newCustomer(firmA, "Race");
        Map<String, Object> bill = new HashMap<>();
        bill.put("customerId", c.getId());
        bill.put("items", List.of(Map.of("productId", product, "quantity", 1)));   // Rs 100 on credit
        bill.put("paidAmount", 0);
        String payUrl = "/api/v1/customers/" + c.getId() + "/payments";

        Future<MvcResult> b, p;
        switch (mode) {
            case EXACT -> {
                Map<String, Object> pay = Map.of("amount", 100, "paymentMode", "CASH");
                Connection hold = holdRow("customers", c.getId(), "FOR NO KEY UPDATE");
                b = pool.submit(() -> call(owner, firmA, post("/api/v1/bills"), bill));
                awaitLockWaiters("%from customers%", 1, 10_000);   // bill inserted, waiting at the customer lock
                p = pool.submit(() -> call(owner, firmA, post(payUrl), pay));
                awaitLockWaiters("%from customers%", 2, 10_000);   // payment listed open bills (none), waits too
                release(hold);
            }
            case FORCED -> {
                long oldBill = dueBill(firmA, c.getId(), oldProduct, 1).path("id").asLong();   // Rs 50 open
                Map<String, Object> pay = Map.of("amount", 150, "paymentMode", "CASH");
                Connection hold = holdRow("bills", oldBill, "FOR UPDATE");
                p = pool.submit(() -> call(owner, firmA, post(payUrl), pay));
                awaitLockWaiters("%from bills%", 1, 10_000);       // payment's open-bills SELECT started, waits on the old bill
                b = pool.submit(() -> call(owner, firmA, post("/api/v1/bills"), bill));
                doneOrWaiting(b, "%from customers%");              // the new bill commits meanwhile (or, fixed, waits for the payment's customer lock)
                release(hold);
            }
            default -> {
                Map<String, Object> pay = Map.of("amount", 100, "paymentMode", "CASH");
                CountDownLatch go = new CountDownLatch(1);
                b = pool.submit(() -> { go.await(); return call(owner, firmA, post("/api/v1/bills"), bill); });
                p = pool.submit(() -> { go.await(); return call(owner, firmA, post(payUrl), pay); });
                go.countDown();
            }
        }
        int bs = status(b.get(30, TimeUnit.SECONDS));
        int ps = status(p.get(30, TimeUnit.SECONDS));
        BigDecimal balance = jdbc.queryForObject("SELECT total_due FROM customers WHERE id = ?", BigDecimal.class, c.getId());
        BigDecimal billsDue = jdbc.queryForObject("SELECT COALESCE(SUM(due_amount), 0) FROM bills WHERE customer_id = ? AND status = 'ACTIVE'",
                BigDecimal.class, c.getId());
        return new Outcome(bs, ps, balance, billsDue);
    }

    private Outcome supplierRound(long product, Mode mode, ExecutorService pool) throws Exception {
        long s = supplier(firmA, "Race Supplier");
        Map<String, Object> purchase = purchaseBody(s, product, 1, 100);                  // Rs 100 on credit
        String payUrl = "/api/v1/suppliers/" + s + "/payments";

        Future<MvcResult> b, p;
        switch (mode) {
            case EXACT -> {
                Map<String, Object> pay = Map.of("amount", 100, "paymentMode", "CASH");
                Connection hold = holdRow("suppliers", s, "FOR NO KEY UPDATE");
                b = pool.submit(() -> call(owner, firmA, post("/api/v1/purchases"), purchase));
                awaitLockWaiters("%from suppliers%", 1, 10_000);
                p = pool.submit(() -> call(owner, firmA, post(payUrl), pay));
                awaitLockWaiters("%from suppliers%", 2, 10_000);
                release(hold);
            }
            case FORCED -> {
                MvcResult old = call(owner, firmA, post("/api/v1/purchases"), purchaseBody(s, product, 1, 50));   // Rs 50 open
                assertStatus(old, 201);
                long oldPurchase = body(old).path("id").asLong();
                Map<String, Object> pay = Map.of("amount", 150, "paymentMode", "CASH");
                Connection hold = holdRow("purchases", oldPurchase, "FOR UPDATE");
                p = pool.submit(() -> call(owner, firmA, post(payUrl), pay));
                awaitLockWaiters("%from purchases%", 1, 10_000);
                b = pool.submit(() -> call(owner, firmA, post("/api/v1/purchases"), purchase));
                doneOrWaiting(b, "%from suppliers%");
                release(hold);
            }
            default -> {
                Map<String, Object> pay = Map.of("amount", 100, "paymentMode", "CASH");
                CountDownLatch go = new CountDownLatch(1);
                b = pool.submit(() -> { go.await(); return call(owner, firmA, post("/api/v1/purchases"), purchase); });
                p = pool.submit(() -> { go.await(); return call(owner, firmA, post(payUrl), pay); });
                go.countDown();
            }
        }
        int bs = status(b.get(30, TimeUnit.SECONDS));
        int ps = status(p.get(30, TimeUnit.SECONDS));
        BigDecimal balance = supplierDue(s);
        BigDecimal docsDue = jdbc.queryForObject("SELECT COALESCE(SUM(due_amount), 0) FROM purchases WHERE supplier_id = ? AND status = 'RECEIVED'",
                BigDecimal.class, s);
        return new Outcome(bs, ps, balance, docsDue);
    }

    /**
     * Forced mode: waits until the new document has committed, or is waiting on a lock whose SQL
     * matches {@code like}. Once the payment locks the customer (supplier) before listing its
     * open documents, the new one waits for the payment, which waits for the row this test
     * holds: waiting for it to commit first would only deadlock the test itself.
     */
    private void doneOrWaiting(Future<?> doc, String like) throws InterruptedException {
        long end = System.currentTimeMillis() + 30_000;
        while (!doc.isDone() && lockWaiters(like) == 0 && System.currentTimeMillis() < end) Thread.sleep(20);
    }

    private int race(boolean customer, Mode mode, int attempts) throws Exception {
        String label = (customer ? "customer " : "supplier ") + mode.name().toLowerCase();
        long product = product(firmA, "Race Item", 100, 10_000);
        long oldProduct = product(firmA, "Old Item", 50, 10_000);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        int reproduced = 0;
        List<String> lines = new ArrayList<>();
        try {
            for (int i = 1; i <= attempts; i++) {
                Outcome o = customer ? customerRound(product, oldProduct, mode, pool) : supplierRound(product, mode, pool);
                if (o.broken()) reproduced++;
                lines.add("attempt " + i + ": new " + (customer ? "bill" : "purchase") + " HTTP " + o.docStatus()
                        + ", payment HTTP " + o.payStatus() + " -> balance=" + o.balance() + " vs still due on "
                        + (customer ? "bills" : "purchases") + "=" + o.docsDue()
                        + (o.broken() ? "  <-- MISMATCH (payment taken off the balance, not off the new document)" : ""));
            }
        } finally {
            pool.shutdownNow();
        }
        lines.forEach(l -> r2(2, label + " " + l));
        r2(2, label + " reproduced in " + reproduced + "/" + attempts + " (expected 0: balance == sum of open dues)");
        return reproduced;
    }

    @Test
    void customerPaymentDuringANewBill_forced() throws Exception {
        assertThat(race(true, Mode.FORCED, FORCED)).as("attempts where the balance and the bills disagree").isZero();
    }

    @Test
    void customerPaymentDuringANewBill_exactScenario() throws Exception {
        assertThat(race(true, Mode.EXACT, EXACT)).as("attempts where the balance and the bills disagree").isZero();
    }

    @Test
    void customerPaymentDuringANewBill_unforced() throws Exception {
        assertThat(race(true, Mode.UNFORCED, UNFORCED)).as("attempts where the balance and the bills disagree").isZero();
    }

    @Test
    void supplierPaymentDuringANewPurchase_forced() throws Exception {
        assertThat(race(false, Mode.FORCED, FORCED)).as("attempts where the balance and the purchases disagree").isZero();
    }

    @Test
    void supplierPaymentDuringANewPurchase_exactScenario() throws Exception {
        assertThat(race(false, Mode.EXACT, EXACT)).as("attempts where the balance and the purchases disagree").isZero();
    }

    @Test
    void supplierPaymentDuringANewPurchase_unforced() throws Exception {
        assertThat(race(false, Mode.UNFORCED, UNFORCED)).as("attempts where the balance and the purchases disagree").isZero();
    }
}
