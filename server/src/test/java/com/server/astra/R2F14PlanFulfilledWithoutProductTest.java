package com.server.astra;

import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MvcResult;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.SoftAssertions.assertSoftly;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * R2-14 (server half): PurchaseService.create passes fulfillsPlanIds to PurchasePlanService.lockPending
 * (lines 112-131), which checks only that each plan is this shop's and PENDING; markFulfilled
 * (lines 134-144) then marks every one FULFILLED by the purchase. Nothing compares a plan's product
 * (or quantity) with the purchase's lines.
 * <p>
 * Scenario: pending plans for Rice and Wheat are converted into a purchase; Rice is removed from the
 * draft and only Wheat is saved, with both plan ids (the client keeps fulfillsPlanIds unchanged).
 * <p>
 * Correct behaviour: the Rice plan is not marked fulfilled (it stays PENDING, or the purchase is
 * refused).
 */
class R2F14PlanFulfilledWithoutProductTest extends R2TestBase {

    private long plan(long product, long supplier) throws Exception {
        MvcResult r = call(owner, firmA, post("/api/v1/purchase-plans"),
                Map.of("productId", product, "quantity", 10, "supplierId", supplier));
        assertStatus(r, 201);
        return body(r).path("id").asLong();
    }

    private Map<String, Object> planRow(long id) {
        return jdbc.queryForMap("SELECT status, fulfilled_purchase_id FROM purchase_plans WHERE id = ?", id);
    }

    @Test
    void aPlanWhoseProductIsNotInThePurchaseStaysPending() throws Exception {
        long rice = product(firmA, "Rice", 60, 0);
        long wheat = product(firmA, "Wheat", 40, 0);
        long supplier = supplier(firmA, "Grain Supplier");
        long ricePlan = plan(rice, supplier);
        long wheatPlan = plan(wheat, supplier);

        Map<String, Object> purchase = new HashMap<>(purchaseBody(supplier, wheat, 10, 30));   // Wheat only
        purchase.put("fulfillsPlanIds", List.of(ricePlan, wheatPlan));                       // both plans still listed
        MvcResult r = call(owner, firmA, post("/api/v1/purchases"), purchase);

        Map<String, Object> riceAfter = planRow(ricePlan);
        Map<String, Object> wheatAfter = planRow(wheatPlan);
        int riceStock = stock(rice);
        r2(14, "purchase of Wheat x10 with fulfillsPlanIds=[Rice plan " + ricePlan + ", Wheat plan " + wheatPlan + "] -> HTTP "
                + status(r) + " id=" + body(r).path("id"));
        r2(14, "observed: Rice plan " + riceAfter + " (Rice stock " + riceStock + "), Wheat plan " + wheatAfter
                + " | expected: Rice plan PENDING (no Rice received), or the purchase refused");

        assertSoftly(s -> s.assertThat(riceAfter.get("status")).as("Rice plan status after a purchase without Rice")
                .isNotEqualTo("FULFILLED"));
    }
}
