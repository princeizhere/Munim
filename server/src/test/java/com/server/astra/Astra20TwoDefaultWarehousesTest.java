package com.server.astra;

import com.server.service.StockService;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MvcResult;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doAnswer;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;

/**
 * AS-20: WarehouseService.setDefault reads the current default without a lock
 * (StockService.defaultWarehouse, a plain findFirst), then clears it and sets the new one.
 * Nothing (no lock, version or unique partial index) keeps one default per shop.
 * <p>
 * Two owners' sessions make B and C default at the same moment while A is default.
 * Correct behaviour: exactly one default afterwards.
 * <p>
 * Forced: a spy holds each request right after it read the current default until both have
 * read it (the interleaving the finding describes). Unforced: both requests just start together.
 */
class Astra20TwoDefaultWarehousesTest extends AstraTestBase {

    private static final int ATTEMPTS = 5;
    private static final int UNFORCED_ATTEMPTS = 20;

    private int defaults() {
        return jdbc.queryForObject("SELECT count(*) FROM warehouses WHERE shop_id = ? AND is_default", Integer.class, firmA.getId());
    }

    private List<Integer> bothAtOnce(long b, long c) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            CountDownLatch go = new CountDownLatch(1);
            Future<MvcResult> x = pool.submit(() -> { go.await(); return call(owner, firmA, patch("/api/v1/warehouses/" + b + "/default")); });
            Future<MvcResult> y = pool.submit(() -> { go.await(); return call(owner, firmA, patch("/api/v1/warehouses/" + c + "/default")); });
            go.countDown();
            return List.of(status(x.get(30, TimeUnit.SECONDS)), status(y.get(30, TimeUnit.SECONDS)));
        } finally {
            pool.shutdown();
        }
    }

    private int race(String label, int attempts, boolean forced) throws Exception {
        long a = defaultWarehouseId(firmA);
        long b = warehouse(firmA, "B", false);
        long c = warehouse(firmA, "C", false);
        StockService spy = spyOf(stockService);
        int reproduced = 0;
        List<String> lines = new ArrayList<>();
        for (int attempt = 1; attempt <= attempts; attempt++) {
            // A back to the only default: cleared first, as one default per shop is now a unique index.
            jdbc.update("UPDATE warehouses SET is_default = false WHERE shop_id = ? AND id <> ?", firmA.getId(), a);
            jdbc.update("UPDATE warehouses SET is_default = true WHERE id = ?", a);
            if (forced) {
                CyclicBarrier bothRead = new CyclicBarrier(2);
                AtomicInteger held = new AtomicInteger();
                Long shopId = firmA.getId();
                doAnswer(inv -> {
                    Object current = inv.callRealMethod();
                    if (shopId.equals(inv.getArgument(0)) && held.getAndIncrement() < 2) {
                        try {
                            bothRead.await(3, TimeUnit.SECONDS);
                        } catch (TimeoutException | BrokenBarrierException serialised) {
                            // Fixed code reads the default only under the shop's row lock, so the
                            // other change can't read it until this one commits: the hold gives up
                            // and the request goes on (unfixed, both reads meet here at once).
                        }
                    }
                    return current;
                }).when(spy).defaultWarehouse(anyLong());
            }
            List<Integer> statuses = bothAtOnce(b, c);
            int defaults = defaults();
            List<Long> ids = jdbc.queryForList("SELECT id FROM warehouses WHERE shop_id = ? AND is_default ORDER BY id",
                    Long.class, firmA.getId());
            if (defaults != 1) reproduced++;
            lines.add("attempt " + attempt + ": statuses[B, C]=" + statuses + " defaults=" + ids
                    + " (A=" + a + " B=" + b + " C=" + c + ")" + (defaults != 1 ? "  <-- " + defaults + " DEFAULTS" : ""));
        }
        lines.forEach(l -> log("AS-20 " + label, l));
        log("AS-20 " + label, "reproduced in " + reproduced + "/" + attempts);
        return reproduced;
    }

    @Test
    void twoDefaultChangesAtOnceLeaveOneDefault_forcedInterleaving() throws Exception {
        assertThat(race("forced", ATTEMPTS, true)).as("attempts ending with more than one default").isZero();
    }

    @Test
    void twoDefaultChangesAtOnceLeaveOneDefault_unforced() throws Exception {
        assertThat(race("unforced", UNFORCED_ATTEMPTS, false)).as("attempts ending with more than one default").isZero();
    }
}
