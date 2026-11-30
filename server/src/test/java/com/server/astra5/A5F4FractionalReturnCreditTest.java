package com.server.astra5;

import tools.jackson.databind.JsonNode;
import com.server.model.FirmRole;
import com.server.model.User;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MvcResult;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * A5-4 (medium): each sale return's value was rounded on its own (0.005 x Rs 1 = 0.005 -> Rs 0.01),
 * and only the bill's whole remaining value capped it. One hundred returns of 0.005 of a Rs 1 line
 * credit Rs 1.00 while only 0.5 units come back: the whole bill is cleared from the customer's
 * due, or, on a paid bill, Rs 1.00 is recorded as refunded.
 * <p>
 * Correct behaviour: what a line's returns credit in all follows the quantity returned in all
 * (0.5 of a Rs 1 line credits Rs 0.50), and the rest of the line still credits the rest exactly.
 */
class A5F4FractionalReturnCreditTest extends A5TestBase {

    private long customer() throws Exception {
        MvcResult made = call(owner, firmA, post("/api/v1/customers"), Map.of("name", "Returns " + run + " " + seq()));
        assertThat(status(made)).isIn(200, 201);
        return body(made).path("id").asLong();
    }

    private JsonNode bill(long customer, long product, int paid) throws Exception {
        MvcResult r = call(owner, firmA, post("/api/v1/bills"), Map.of("customerId", customer, "paidAmount", paid,
                "paymentMode", "CASH", "items", List.of(Map.of("productId", product, "quantity", 1))));
        assertStatus(r, 201);
        return body(r);
    }

    private MvcResult giveBack(User who, long billId, long itemId, String qty, String refundMode) throws Exception {
        Map<String, Object> req = new HashMap<>();
        req.put("items", List.of(Map.of("billItemId", itemId, "quantity", new BigDecimal(qty))));
        if (refundMode != null) req.put("refundMode", refundMode);
        return call(who, firmA, post("/api/v1/bills/" + billId + "/returns"), req);
    }

    private BigDecimal due(long customer) {
        return jdbc.queryForObject("SELECT total_due FROM customers WHERE id = ?", BigDecimal.class, customer);
    }

    @Test
    void a5_4_hundredReturnsOfHalfAPaisa_creditOnlyWhatCameBack() throws Exception {
        User accountant = staff("accountant", FirmRole.ACCOUNTANT);
        long p = product(firmA, "Rs1 return " + run, 1, 5);

        // Unpaid: the credit comes off the due.
        long c1 = customer();
        JsonNode unpaid = bill(c1, p, 0);
        long b1 = unpaid.path("id").asLong();
        long i1 = unpaid.path("items").get(0).path("id").asLong();
        JsonNode last = null;
        for (int k = 0; k < 100; k++) {
            MvcResult r = giveBack(accountant, b1, i1, "0.005", null);
            assertStatus(r, 201);
            last = body(r);
        }
        BigDecimal returned1 = last.path("returnedAmount").decimalValue();
        log("A5-4", String.format("accountant: 100 returns of 0.005 of a 1 x Rs 1 unpaid bill -> returned qty %s,"
                        + " credited Rs %s, bill due %s, customer due %s, stock %s (of 4 left after the sale)",
                last.path("items").get(0).path("returnedQuantity").asString(), returned1.toPlainString(),
                last.path("dueAmount").asString(), due(c1).toPlainString(), stock(p).toPlainString()));

        // Paid: the credit is refunded.
        long c2 = customer();
        JsonNode paid = bill(c2, p, 1);
        long b2 = paid.path("id").asLong();
        long i2 = paid.path("items").get(0).path("id").asLong();
        for (int k = 0; k < 100; k++) {
            MvcResult r = giveBack(accountant, b2, i2, "0.005", "CASH");
            assertStatus(r, 201);
            last = body(r);
        }
        BigDecimal refunded2 = last.path("refundedAmount").decimalValue();
        log("A5-4", String.format("accountant: 100 returns of 0.005 of a paid 1 x Rs 1 bill -> returned qty %s,"
                        + " recorded refund Rs %s", last.path("items").get(0).path("returnedQuantity").asString(),
                refunded2.toPlainString()));

        assertThat(returned1).as("0.5 of a Rs 1 line credits Rs 0.50").isEqualByComparingTo("0.50");
        assertThat(due(c1)).as("Rs 0.50 is still owed for the 0.5 kept").isEqualByComparingTo("0.50");
        assertThat(refunded2).as("0.5 of a paid Rs 1 line refunds Rs 0.50").isEqualByComparingTo("0.50");

        // The rest of the line still credits the rest, to the paisa.
        MvcResult rest = giveBack(accountant, b1, i1, "0.5", null);
        assertStatus(rest, 201);
        assertThat(body(rest).path("returnedAmount").decimalValue()).isEqualByComparingTo("1.00");
        assertThat(due(c1)).isEqualByComparingTo("0");
    }
}
