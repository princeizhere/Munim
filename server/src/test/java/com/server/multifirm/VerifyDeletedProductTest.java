package com.server.multifirm;

import tools.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MvcResult;

import java.time.LocalDate;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

/**
 * B2-1: deleting (soft-deleting) a product that is on this month's bills, a purchase and a
 * purchase plan. Product has @SQLRestriction("is_active = true"); the
 * purchase pages read it through lazy proxies. Correct behaviour: those pages keep working.
 */
class VerifyDeletedProductTest extends VerifyFixtures {

    private void deleteProduct(long productId) throws Exception {
        assertStatus(call(owner, firmA, delete("/api/v1/products/" + productId)), 204);
        assertThat(jdbc.queryForObject("SELECT is_active FROM products WHERE id = ?", Boolean.class, productId)).isFalse();
    }

    private static String describe(MvcResult r) throws Exception {
        return r.getResponse().getStatus() + " " + r.getResponse().getContentAsString();
    }

    @Test
    void purchasesListStillWorksAfterAProductOnAPurchaseIsDeleted() throws Exception {
        long product = product(firmA, "Tata Salt", 25, 0, null);
        long supplier = supplier(firmA, "Salt Supplier");
        duePurchase(firmA, supplier, product, 10, 20);
        assertStatus(call(owner, firmA, get("/api/v1/purchases")), 200);

        deleteProduct(product);
        MvcResult after = call(owner, firmA, get("/api/v1/purchases"));
        System.out.println("[VERIFY B2-1 purchases list] after delete -> " + describe(after));
        assertStatus(after, 200);
    }

    @Test
    void purchaseWithADeletedProductCanStillBeCancelled() throws Exception {
        long product = product(firmA, "Maggi", 14, 0, null);
        long supplier = supplier(firmA, "Noodle Supplier");
        JsonNode purchase = duePurchase(firmA, supplier, product, 10, 12);
        long id = purchase.path("id").asLong();

        deleteProduct(product);
        MvcResult cancel = call(owner, firmA, patch("/api/v1/purchases/" + id + "/cancel"));
        System.out.println("[VERIFY B2-1 purchase cancel] after delete -> " + describe(cancel));
        assertStatus(cancel, 200);
        assertThat(jdbc.queryForObject("SELECT status FROM purchases WHERE id = ?", String.class, id)).isEqualTo("CANCELLED");
    }

    @Test
    void purchasePlansListStillWorksAfterAPlannedProductIsDeleted() throws Exception {
        long product = product(firmA, "Surf Excel", 99, 0, null);
        MvcResult plan = call(owner, firmA, post("/api/v1/purchase-plans"), Map.of("productId", product, "quantity", 5));
        assertStatus(plan, 201);
        assertStatus(call(owner, firmA, get("/api/v1/purchase-plans")), 200);

        deleteProduct(product);
        MvcResult after = call(owner, firmA, get("/api/v1/purchase-plans"));
        System.out.println("[VERIFY B2-1 purchase plans] after delete -> " + describe(after));
        assertStatus(after, 200);
    }
}
