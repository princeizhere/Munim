package com.server.astra;

import tools.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MvcResult;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.SoftAssertions.assertSoftly;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * S-1 (security review 25 Oct): BillService.create checks the catalogue selling price for people
 * without BILLING_PRICE_CHANGE (lines 145-146), but applies the request's discountType /
 * discountAmount (lines 166-177) with no permission check. A cashier can therefore sell a stocked
 * product for less than its selling price, down to zero, through a discount.
 * <p>
 * Correct behaviour (the Owner/Manager-only price rule): a cashier's bill with a discount is refused,
 * and nothing leaves stock.
 */
class SecF1DiscountBypassTest extends R2TestBase {

    static void sec(String line) {
        System.out.println("[SEC S-1] " + line);
    }

    private MvcResult bill(Long customerId, long product, int qty, Object unitPrice, String type, Object discount, Object paid)
            throws Exception {
        Map<String, Object> item = new HashMap<>();
        item.put("productId", product);
        item.put("quantity", qty);
        if (unitPrice != null) item.put("unitPrice", unitPrice);
        Map<String, Object> req = new HashMap<>();
        if (customerId != null) req.put("customerId", customerId);
        req.put("items", List.of(item));
        if (type != null) req.put("discountType", type);
        if (discount != null) req.put("discountAmount", discount);
        req.put("paidAmount", paid);
        if (paid instanceof Number n && n.doubleValue() > 0) req.put("paymentMode", "CASH");
        return call(cashier, firmA, post("/api/v1/bills"), req);
    }

    private String saved(MvcResult r) throws Exception {
        if (status(r) != 201) return "HTTP " + status(r) + " " + body(r).path("error").asString(body(r).toString());
        JsonNode b = body(r);
        return "HTTP 201 subtotal=" + b.path("subtotal").asString() + " discount=" + b.path("discountAmount").asString()
                + " (" + b.path("discountType").asString() + ") total=" + b.path("totalAmount").asString()
                + " paid=" + b.path("paidAmount").asString() + " due=" + b.path("dueAmount").asString();
    }

    @Test
    void aCashierCannotSellBelowTheSellingPriceThroughADiscount() throws Exception {
        long salt = product(firmA, "Tata Salt", 100, 10);
        long customer = newCustomer(firmA, "Buyer").getId();

        // Baseline: the price rule itself works for a cashier.
        MvcResult lowerPrice = bill(customer, salt, 1, 40, null, null, 0);
        MvcResult zeroPrice = bill(customer, salt, 1, 0, null, null, 0);
        int s0 = stock(salt);

        // 100% discount, nothing paid, no customer: no due can arise.
        MvcResult full = bill(null, salt, 1, null, "PERCENT", 100, 0);
        int s1 = stock(salt);
        // Same with a flat discount equal to the price.
        MvcResult flatFull = bill(null, salt, 1, null, "FLAT", 100, 0);
        int s2 = stock(salt);
        // Partial: 60% off, the rest kept as the customer's due.
        MvcResult partial = bill(customer, salt, 1, null, "PERCENT", 60, 0);
        int s3 = stock(salt);
        // Out of range discounts (negative total) for completeness.
        MvcResult over = bill(null, salt, 1, null, "PERCENT", 150, 0);
        int s4 = stock(salt);

        sec("product Tata Salt sells at Rs 100, stock 10; actor = cashier of firm A (no BILLING_PRICE_CHANGE)");
        sec("baseline unitPrice 40  -> " + saved(lowerPrice) + " | stock " + s0);
        sec("baseline unitPrice 0   -> " + saved(zeroPrice));
        sec("PERCENT 100, paid 0    -> " + saved(full) + " | stock " + s0 + " -> " + s1);
        sec("FLAT 100, paid 0       -> " + saved(flatFull) + " | stock " + s1 + " -> " + s2);
        sec("PERCENT 60, customer   -> " + saved(partial) + " | stock " + s2 + " -> " + s3);
        sec("PERCENT 150            -> " + saved(over) + " | stock " + s3 + " -> " + s4);
        Long zeroBills = jdbc.queryForObject(
                "SELECT count(*) FROM bills WHERE shop_id = ? AND total_amount = 0 AND due_amount = 0", Long.class, firmA.getId());
        sec("bills saved in firm A with total 0 and due 0: " + zeroBills + " | expected: discounted bills refused (403), stock stays 10");

        assertSoftly(s -> {
            s.assertThat(status(lowerPrice)).as("baseline: lower unit price refused").isEqualTo(403);
            s.assertThat(status(full)).as("cashier PERCENT 100 discount").isEqualTo(403);
            s.assertThat(status(flatFull)).as("cashier FLAT 100 discount").isEqualTo(403);
            s.assertThat(status(partial)).as("cashier PERCENT 60 discount").isEqualTo(403);
            s.assertThat(stock(salt)).as("stock after the cashier's discounted bills").isEqualTo(10);
        });
    }
}
