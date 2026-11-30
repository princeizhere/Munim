package com.server.astra;

import com.server.model.Shop;
import com.server.model.User;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MvcResult;

import java.sql.Connection;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.*;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * S-6 (security review 25 Oct): BillService.create locks every product id on the request
 * (lines 104-108, ProductRepository.findByIdForUpdate: {@code WHERE p.id = :id}, no firm) before
 * the item loop checks that the product is the caller's firm's (line 141). So firm A's request
 * holds a row lock on firm B's product until A's transaction ends, even though it is refused.
 * <p>
 * Held deterministically: A's bill lists B's product (lower id) and one of A's own products (higher
 * id). The test holds A's product row from its own connection, so A's request locks B's product,
 * then waits. Meanwhile B's owner bills B's product.
 * <p>
 * Firm B here belongs to a different owner from firm A (two unrelated businesses).
 * Correct behaviour: B's bill is not held up by A's request (it completes while A is still waiting),
 * and A's request is refused.
 */
class SecF6CrossFirmLockTest extends R2TestBase {

    private static final int RUNS = 3;

    static void sec(String line) {
        System.out.println("[SEC S-6] " + line);
    }

    private MvcResult bill(User who, Shop firm, List<Long> productIds, Integer paid) throws Exception {
        List<Map<String, Object>> items = new ArrayList<>();
        for (Long id : productIds) items.add(Map.of("productId", id, "quantity", 1));
        Map<String, Object> req = new HashMap<>();
        req.put("items", items);
        req.put("paidAmount", paid);
        if (paid > 0) req.put("paymentMode", "CASH");
        return call(who, firm, post("/api/v1/bills"), req);
    }

    @Test
    void anotherFirmsRefusedBillDoesNotBlockThisFirmsStock() throws Exception {
        // An unrelated business: its own owner and firm.
        User ownerB = user("ownerB", User.Role.OWNER, null);
        Shop otherFirm = shop("Sec6 Other", ownerB, Shop.Status.ACTIVE);

        ExecutorService pool = Executors.newFixedThreadPool(2);
        int reproduced = 0;
        try {
            for (int run = 1; run <= RUNS; run++) {
                // B's product first, so it has the lower id and is locked first.
                long pB = productAs(ownerB, otherFirm, "Rice " + run, 50, 100);
                long pA = product(firmA, "Dal " + run, 60, 100);
                assertThat(pB).isLessThan(pA);

                Connection hold = holdRow("products", pA, "FOR UPDATE");
                Future<MvcResult> a = pool.submit(() -> bill(cashier, firmA, List.of(pB, pA), 0));
                int aWaiting = awaitLockWaiters("%from products%for %update%", 1, 10_000);

                long t0 = System.nanoTime();
                Future<MvcResult> b = pool.submit(() -> bill(ownerB, otherFirm, List.of(pB), 50));
                MvcResult bDone = null;
                try {
                    bDone = b.get(3, TimeUnit.SECONDS);
                } catch (TimeoutException e) {
                    // B is blocked behind A
                }
                long bWhileHeldMs = (System.nanoTime() - t0) / 1_000_000;
                int waiters = lockWaiters("%from products%for %update%");
                boolean blocked = bDone == null;

                release(hold);
                MvcResult aRes = a.get(30, TimeUnit.SECONDS);
                if (bDone == null) bDone = b.get(30, TimeUnit.SECONDS);
                long bTotalMs = (System.nanoTime() - t0) / 1_000_000;
                if (blocked) reproduced++;

                sec("run " + run + ": firm A cashier bills [B's product " + pB + ", A's product " + pA + "]; A waiting at a lock: "
                        + aWaiting + "; firm B owner bills B's product " + pB + " -> "
                        + (blocked ? "BLOCKED for " + bWhileHeldMs + " ms while A held its lock (" + waiters + " requests waiting on product locks)"
                                   : "done in " + bWhileHeldMs + " ms")
                        + "; after A ended: A HTTP " + status(aRes) + " (" + body(aRes).path("error").asString() + "), B HTTP "
                        + status(bDone) + " after " + bTotalMs + " ms; B stock now " + stock(pB));
            }
        } finally {
            pool.shutdownNow();
        }
        sec("B's bill blocked by A's refused request in " + reproduced + "/" + RUNS + " runs (expected 0)");
        assertThat(reproduced).as("runs where firm A's refused bill blocked firm B's stock change").isZero();
    }

    private long productAs(User who, Shop firm, String name, int price, int stock) throws Exception {
        MvcResult r = call(who, firm, post("/api/v1/products"),
                Map.of("name", name, "sellingPrice", price, "stockQuantity", stock));
        assertStatus(r, 201);
        return body(r).path("id").asLong();
    }
}
