package com.server.multifirm;

import tools.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MvcResult;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

/**
 * Only the Owner and a Manager may bill a catalogue product at a price other than its
 * selling price (BILLING_PRICE_CHANGE). Others bill at the selling price; an item that isn't
 * in the catalogue (a custom line) is the Owner's and a Manager's alone (27 Oct 2026, see
 * PriceRuleTest).
 * M is a cashier in firm A and a manager in firm B.
 */
class BillPriceChangeTest extends VerifyFixtures {

    /** An unpaid bill (kept as the customer's due), so only the price decides. */
    private MvcResult bill(com.server.model.User who, com.server.model.Shop firm, Map<String, Object> item) throws Exception {
        return call(who, firm, post("/api/v1/bills"), Map.of(
                "customerId", newCustomer(firm, "Buyer").getId(), "items", List.of(item), "paidAmount", 0));
    }

    private long billCount(com.server.model.Shop firm) {
        return jdbc.queryForObject("SELECT count(*) FROM bills WHERE shop_id = ?", Long.class, firm.getId());
    }

    @Test
    void aCashierBillsAtTheSellingPrice() throws Exception {
        long salt = product(firmA, "Tata Salt", 28, 50, null);
        assertStatus(bill(cashier, firmA, Map.of("productId", salt, "quantity", 1)), 201);
        assertStatus(bill(cashier, firmA, Map.of("productId", salt, "quantity", 1, "unitPrice", 28)), 201);
    }

    @Test
    void aCashierCannotBillAtADifferentPrice() throws Exception {
        long salt = product(firmA, "Tata Salt", 28, 50, null);
        long before = billCount(firmA);
        MvcResult r = bill(cashier, firmA, Map.of("productId", salt, "quantity", 1, "unitPrice", 25));
        assertStatus(r, 403);
        assertThat(body(r).path("error").asString())
                .startsWith("Only the Owner or a Manager can bill Tata Salt")
                .endsWith("at a different price. It sells at Rs 28.");
        assertThat(billCount(firmA)).isEqualTo(before);
        assertThat(stock(salt)).isEqualTo(50);
    }

    @Test
    void theOwnerAndAManagerCan() throws Exception {
        long saltA = product(firmA, "Tata Salt", 28, 50, null);
        long saltB = product(firmB, "Tata Salt", 28, 50, null);
        MvcResult owners = bill(owner, firmA, Map.of("productId", saltA, "quantity", 1, "unitPrice", 25));
        assertStatus(owners, 201);
        assertThat(body(owners).path("items").get(0).path("unitPrice").decimalValue()).isEqualByComparingTo("25");
        // The same person is a manager in B and a cashier in A: the firm's role decides.
        assertStatus(bill(mixed, firmB, Map.of("productId", saltB, "quantity", 1, "unitPrice", 25)), 201);
        assertStatus(bill(mixed, firmA, Map.of("productId", saltA, "quantity", 1, "unitPrice", 25)), 403);
    }

    @Test
    void typedInItems_needTheOwnerOrAManager() throws Exception {
        Map<String, Object> jaggery = Map.of("customName", "Loose jaggery", "quantity", 2, "unitPrice", 45);
        assertStatus(bill(cashier, firmA, jaggery), 403);
        assertStatus(bill(mixed, firmB, jaggery), 201);
    }

    /**
     * Editing a bill needs BILLS_MANAGE and BILLING_CREATE, which today only the Owner and a
     * Manager hold, and both may change prices. (The edit rule, keep a line's earlier price
     * or bill at the selling price, guards any future role that may edit but not reprice.)
     */
    @Test
    void editingABill_aCashierCantAtAll_aManagerMayReprice() throws Exception {
        long salt = product(firmB, "Tata Salt", 28, 50, null);
        JsonNode saved = body(bill(owner, firmB, Map.of("productId", salt, "quantity", 1)));
        long id = saved.path("id").asLong();
        long customerId = saved.path("customerId").asLong();

        MvcResult repriced = call(mixed, firmB, put("/api/v1/bills/" + id), Map.of("customerId", customerId,
                "items", List.of(Map.of("productId", salt, "quantity", 2, "unitPrice", 20))));
        assertStatus(repriced, 200);
        assertThat(body(repriced).path("items").get(0).path("unitPrice").decimalValue()).isEqualByComparingTo("20");

        long saltA = product(firmA, "Tata Salt", 28, 50, null);
        long idA = body(bill(owner, firmA, Map.of("productId", saltA, "quantity", 1))).path("id").asLong();
        assertStatus(call(cashier, firmA, put("/api/v1/bills/" + idA), Map.of(
                "items", List.of(Map.of("productId", saltA, "quantity", 2)))), 403);
    }

    @Test
    void aProductWithNoSellingPriceNeedsTheOwnerOrAManager() throws Exception {
        long jaggery = product(firmA, "Jaggery", 1, 50, null);
        jdbc.update("UPDATE products SET selling_price = 0 WHERE id = ?", jaggery); // e.g. imported unpriced
        MvcResult r = bill(cashier, firmA, Map.of("productId", jaggery, "quantity", 1, "unitPrice", 40));
        assertStatus(r, 403);
        assertThat(body(r).path("error").asString()).contains("has no selling price yet");
        assertStatus(bill(owner, firmA, Map.of("productId", jaggery, "quantity", 1, "unitPrice", 40)), 201);
    }
}
