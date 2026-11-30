package com.server.astra;

import tools.jackson.databind.JsonNode;
import com.server.model.ActivityAction;
import com.server.service.ActivityService;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MvcResult;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

/**
 * R2-5: WarehouseService.update (lines 69-79) reads the warehouse without the shop lock that default
 * changes take, and Warehouse has no @Version / @DynamicUpdate, so its save writes every column,
 * is_default included, from what it read.
 * <p>
 * Forced: A is default. A rename of B reads B (is_default=false) and is then held (a spy on
 * StockService.defaultWarehouse, which the rename calls in unitsOf right before its UPDATE is
 * flushed) while B is made the default and that commits; then the rename goes on.
 * Unforced: the rename and the default change just start together. (The default change also
 * saves the whole Warehouse it read, so there the rename is the update that can be lost.)
 * <p>
 * Correct behaviour: B ends up renamed AND the default, exactly one default, and no new
 * "Main Godown" appears.
 */
class R2F5WarehouseRenameRaceTest extends R2TestBase {

    private static final int FORCED = 5;
    private static final int UNFORCED = 20;
    private static final String RENAME_THREAD = "r2-5-rename";

    /** The rename's hold point: its activity record, after B is read and renamed, before its UPDATE is flushed. */
    @MockitoSpyBean ActivityService activityService;

    private List<Map<String, Object>> warehouses() {
        return jdbc.queryForList("SELECT id, name, is_default FROM warehouses WHERE shop_id = ? ORDER BY id", firmA.getId());
    }

    private int defaults() {
        return jdbc.queryForObject("SELECT count(*) FROM warehouses WHERE shop_id = ? AND is_default", Integer.class, firmA.getId());
    }

    private int race(String label, int attempts, boolean forced) throws Exception {
        // A new firm's default is its Shop (4 Nov 2026), which isn't a godown: A is a godown made the default.
        long a = warehouse(firmA, "A", true);
        long b = warehouse(firmA, "B", false);
        ActivityService spy = spyOf(activityService);
        ExecutorService renamer = Executors.newSingleThreadExecutor(r -> new Thread(r, RENAME_THREAD));
        ExecutorService other = Executors.newSingleThreadExecutor();
        int reproduced = 0;
        List<String> lines = new ArrayList<>();
        try {
            for (int attempt = 1; attempt <= attempts; attempt++) {
                // A back to the only default (cleared first: one default per shop is a unique index).
                // The firm's Shop stays (it isn't a godown; the list adds it back if missing).
                jdbc.update("DELETE FROM warehouse_stock WHERE warehouse_id IN (SELECT id FROM warehouses WHERE shop_id = ? AND id NOT IN (?, ?) AND NOT coalesce(is_shop, false))",
                        firmA.getId(), a, b);
                jdbc.update("DELETE FROM warehouses WHERE shop_id = ? AND id NOT IN (?, ?) AND NOT coalesce(is_shop, false)", firmA.getId(), a, b);
                jdbc.update("UPDATE warehouses SET is_default = false WHERE shop_id = ? AND id <> ?", firmA.getId(), a);
                jdbc.update("UPDATE warehouses SET is_default = true WHERE id = ?", a);
                String newName = "B renamed " + attempt;

                MvcResult setDefault;
                Future<MvcResult> rename;
                if (forced) {
                    CountDownLatch renameRead = new CountDownLatch(1);
                    CountDownLatch defaultCommitted = new CountDownLatch(1);
                    AtomicInteger held = new AtomicInteger();
                    doAnswer(inv -> {
                        if (RENAME_THREAD.equals(Thread.currentThread().getName()) && held.getAndIncrement() == 0) {
                            renameRead.countDown();                       // B read, its UPDATE not yet flushed
                            defaultCommitted.await(10, TimeUnit.SECONDS);
                        }
                        return inv.callRealMethod();
                    }).when(spy).record(anyLong(), eq(ActivityAction.WAREHOUSE_EDITED), anyString(), anyLong(), anyString(), any());
                    rename = renamer.submit(() -> call(owner, firmA, put("/api/v1/warehouses/" + b), Map.of("name", newName)));
                    boolean reached = renameRead.await(10, TimeUnit.SECONDS);
                    setDefault = call(owner, firmA, patch("/api/v1/warehouses/" + b + "/default"));
                    defaultCommitted.countDown();
                    if (!reached) lines.add("attempt " + attempt + ": rename never reached the hold point");
                } else {
                    CountDownLatch go = new CountDownLatch(1);
                    rename = renamer.submit(() -> { go.await(); return call(owner, firmA, put("/api/v1/warehouses/" + b), Map.of("name", newName)); });
                    Future<MvcResult> d = other.submit(() -> { go.await(); return call(owner, firmA, patch("/api/v1/warehouses/" + b + "/default")); });
                    go.countDown();
                    setDefault = d.get(30, TimeUnit.SECONDS);
                }
                MvcResult renamed = rename.get(30, TimeUnit.SECONDS);
                List<Map<String, Object>> after = warehouses();      // before any further request
                int defaultsNow = defaults();
                lines.add("attempt " + attempt + ": rename response " + body(renamed) + "; rows right after both requests " + after);

                // What the next page load does: the app resolves the default warehouse.
                JsonNode list = body(call(owner, firmA, get("/api/v1/warehouses")));
                List<String> listed = new ArrayList<>();
                // The firm's built-in Shop (30 Oct 2026) is listed too; only A and B are godowns.
                int godowns = 0;
                for (JsonNode w : list) {
                    listed.add(w.path("name").asString() + (w.path("isDefault").asBoolean() ? "*" : ""));
                    if (!w.path("isShop").asBoolean()) godowns++;
                }

                boolean bDefault = jdbc.queryForObject("SELECT is_default FROM warehouses WHERE id = ?", Boolean.class, b);
                String bName = jdbc.queryForObject("SELECT name FROM warehouses WHERE id = ?", String.class, b);
                boolean flagLost = defaultsNow != 1 || godowns != 2 || !bDefault;
                boolean renameLost = !newName.equals(bName);
                if (flagLost || renameLost) reproduced++;
                lines.add("attempt " + attempt + ": rename HTTP " + status(renamed) + ", set-default HTTP " + status(setDefault)
                        + " -> B is '" + bName + "' default=" + bDefault + " (defaults in shop=" + defaultsNow + "); next GET /warehouses lists " + listed
                        + (flagLost ? "  <-- B's default flag lost" + (godowns != 2 ? ", a new default was created" : "") : "")
                        + (renameLost ? "  <-- the rename to '" + newName + "' was lost (answered 200)" : ""));
            }
        } finally {
            renamer.shutdownNow();
            other.shutdownNow();
        }
        lines.forEach(l -> r2(5, label + " " + l));
        r2(5, label + " reproduced in " + reproduced + "/" + attempts + " (expected 0: B renamed and the one default, only A and B)");
        return reproduced;
    }

    @Test
    void renameDuringADefaultChangeKeepsTheNewDefault_forced() throws Exception {
        assertThat(race("forced", FORCED, true)).as("attempts that lost the default").isZero();
    }

    /** Control: one after the other, a rename and a default change both stick. */
    @Test
    void renameThenDefaultChangeOneAfterTheOther_control() throws Exception {
        long c = warehouse(firmA, "C", false);
        assertStatus(call(owner, firmA, put("/api/v1/warehouses/" + c), Map.of("name", "C renamed")), 200);
        assertStatus(call(owner, firmA, patch("/api/v1/warehouses/" + c + "/default")), 200);
        Map<String, Object> row = jdbc.queryForMap("SELECT name, is_default FROM warehouses WHERE id = ?", c);
        r2(5, "control (sequential rename, then make default): " + row + "; defaults in shop=" + defaults());
        assertThat(row.get("name")).isEqualTo("C renamed");
        assertThat(row.get("is_default")).isEqualTo(true);
    }

    @Test
    void renameDuringADefaultChangeKeepsTheNewDefault_unforced() throws Exception {
        assertThat(race("unforced", UNFORCED, false)).as("attempts that lost the default").isZero();
    }
}
