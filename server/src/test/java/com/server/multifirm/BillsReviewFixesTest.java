package com.server.multifirm;

import tools.jackson.databind.JsonNode;
import com.server.model.Customer;
import com.server.model.FirmRole;
import com.server.model.User;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MvcResult;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

/**
 * The bills, stock and delivery findings of the combined security review (30 Oct 2026):
 * <ul>
 *   <li>B-M1: a customer's Customers-page payment on a bill stays theirs when the bill goes to another
 *       customer, is deleted or is cancelled: it moves to their other dues, else it's kept as their advance
 *       (since 1 Nov 2026; BillPaymentToLumpSumTest has the rest).</li>
 *   <li>B-M4: returns, stock transfers and the amount collected with a bill edit are safe to retry.</li>
 *   <li>B-M10, B-M11: an edit keeps goods unloaded on Loading &amp; Delivery unloaded, and each line in its own godown.</li>
 *   <li>S-M21: money has at most 2 decimals. B-L4: a bill with goods loaded can't become walk-in. S-M20: its
 *       links stop working when its customer changes. B-L5: stock never goes into a deactivated godown.
 *       S-L5: an Inventory Manager sees no bill money on Loading &amp; Delivery, and only its bills.</li>
 * </ul>
 */
class BillsReviewFixesTest extends VerifyFixtures {

    private long main;   // firm A's default godown
    private Customer ram, shyam;

    @BeforeEach
    void setUp() throws Exception {
        ram = newCustomer(firmA, "Ram");
        shyam = newCustomer(firmA, "Shyam");
        // A new firm's default is its Shop (4 Nov 2026): the main godown here is a godown made the default.
        MvcResult r = call(owner, firmA, post("/api/v1/warehouses"), Map.of("name", "Main Godown " + seq(), "makeDefault", true));
        assertStatus(r, 201);
        main = body(r).path("id").asLong();
    }

    // ───────────────────────────────────────────────────────────── helpers ──

    private long mainGodown() {
        if (main == 0) {
            main = jdbc.queryForObject("SELECT id FROM warehouses WHERE shop_id = ? AND is_default", Long.class, firmA.getId());
        }
        return main;
    }

    private long godown(String name) throws Exception {
        MvcResult r = call(owner, firmA, post("/api/v1/warehouses"), Map.of("name", name + " " + seq()));
        assertStatus(r, 201);
        mainGodown();
        return body(r).path("id").asLong();
    }

    private long shopCounter() {
        mainGodown();
        return jdbc.queryForObject("SELECT id FROM warehouses WHERE shop_id = ? AND is_shop", Long.class, firmA.getId());
    }

    private void transfer(long product, long from, long to, int qty) throws Exception {
        assertStatus(call(owner, firmA, post("/api/v1/inventory/transfer"), Map.of("fromWarehouseId", from,
                "toWarehouseId", to, "items", List.of(Map.of("productId", product, "quantity", qty)))), 204);
    }

    private BigDecimal in(long product, long godown) {
        return jdbc.queryForList("SELECT quantity FROM warehouse_stock WHERE product_id = ? AND warehouse_id = ?",
                BigDecimal.class, product, godown).stream().findFirst().orElse(BigDecimal.ZERO);
    }

    private static Map<String, Object> item(long product, Object qty) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("productId", product);
        m.put("quantity", qty);
        return m;
    }

    private static Map<String, Object> item(long product, Object qty, Object price, Boolean fromShop) {
        Map<String, Object> m = item(product, qty);
        if (price != null) m.put("unitPrice", price);
        if (fromShop != null) m.put("fromShop", fromShop);
        return m;
    }

    private JsonNode bill(Long customerId, Object... items) throws Exception {
        Map<String, Object> req = new HashMap<>();
        if (customerId != null) req.put("customerId", customerId);
        req.put("items", List.of(items));
        req.put("paidAmount", 0);
        MvcResult r = call(owner, firmA, post("/api/v1/bills"), req);
        assertStatus(r, 201);
        return body(r);
    }

    private MvcResult edit(long billId, Long customerId, Object... items) throws Exception {
        Map<String, Object> req = new HashMap<>();
        if (customerId != null) req.put("customerId", customerId);
        req.put("items", List.of(items));
        return call(owner, firmA, put("/api/v1/bills/" + billId), req);
    }

    private MvcResult deleteBill(long billId) throws Exception {
        return call(owner, firmA, delete("/api/v1/bills/" + billId), Map.of("reason", "Billed by mistake"));
    }

    private void lumpSum(Customer c, long amount) throws Exception {
        MvcResult r = call(owner, firmA, post("/api/v1/customers/" + c.getId() + "/payments"),
                Map.of("amount", amount, "paymentMode", "CASH", "allocation", "LUMP_SUM"));
        assertThat(r.getResponse().getStatus()).as(r.getResponse().getContentAsString()).isIn(200, 201);
    }

    private BigDecimal billField(long billId, String column) {
        return jdbc.queryForObject("SELECT " + column + " FROM bills WHERE id = ?", BigDecimal.class, billId);
    }

    /** The Customers-page payment's parts, by the bill they're on. */
    private Map<Long, BigDecimal> sharesOf(Customer c) {
        Map<Long, BigDecimal> out = new LinkedHashMap<>();
        for (Map<String, Object> row : jdbc.queryForList("SELECT p.bill_id, p.amount FROM payments p"
                + " JOIN customer_payments cp ON cp.id = p.customer_payment_id WHERE cp.customer_id = ? ORDER BY p.id", c.getId())) {
            out.merge(((Number) row.get("bill_id")).longValue(), (BigDecimal) row.get("amount"), BigDecimal::add);
        }
        return out;
    }

    private static void is(BigDecimal actual, double expected) {
        assertThat(actual).isEqualByComparingTo(BigDecimal.valueOf(expected));
    }

    private static String error(MvcResult r) throws Exception {
        return r.getResponse().getContentAsString();
    }

    private static String id() {
        return UUID.randomUUID().toString();
    }

    // ───────────────────────────────────────────────────────────── B-M1 ──

    @Test
    void anotherCustomer_neverGetsTheOldOnesLumpSum_itMovesToTheirOtherBills() throws Exception {
        long atta = product(firmA, "Atta", 100, 50, null);
        long x = bill(ram.getId(), item(atta, 1)).path("id").asLong();   // Rs 100, the older
        long y = bill(ram.getId(), item(atta, 2)).path("id").asLong();   // Rs 200
        lumpSum(ram, 60);                                                // all on X: X due 40
        is(billField(x, "paid_amount"), 60);
        is(customerDue(ram.getId()), 240);

        assertStatus(edit(x, shyam.getId(), item(atta, 1)), 200);

        // Shyam owes the whole bill; Ram's Rs 60 now pays Y, and his balance is his bills' dues.
        is(billField(x, "paid_amount"), 0);
        is(billField(x, "due_amount"), 100);
        is(customerDue(shyam.getId()), 100);
        is(billField(y, "paid_amount"), 60);
        is(billField(y, "due_amount"), 140);
        is(customerDue(ram.getId()), 140);
        assertThat(customerDue(ram.getId())).isEqualByComparingTo(activeBillsDue(ram.getId()));
        assertThat(customerDue(shyam.getId())).isEqualByComparingTo(activeBillsDue(shyam.getId()));
        assertThat(sharesOf(ram)).containsOnlyKeys(y);
        // Ram's payment history still shows all of it, on Y.
        JsonNode history = body(call(owner, firmA, GET("/api/v1/customers/" + ram.getId() + "/payments")));
        assertThat(history.get(0).path("paidTo")).hasSize(1);
        assertThat(history.get(0).path("paidTo").get(0).path("id").asLong()).isEqualTo(y);
        String changes = jdbc.queryForObject("SELECT changes FROM audit_log WHERE action = 'BILL_EDITED' AND entity_id = ?",
                String.class, x);
        assertThat(changes).contains("Payment moved", "Rs 60");
    }

    @Test
    void deletingABill_withNowhereElseForTheLumpSum_keepsItAsAdvance_hisNextBillTakesIt() throws Exception {
        long atta = product(firmA, "Atta", 100, 50, null);
        long x = bill(ram.getId(), item(atta, 1)).path("id").asLong();
        lumpSum(ram, 100);                                               // X paid in full
        is(customerDue(ram.getId()), 0);

        // Nothing else to pay (1 Nov 2026: no longer refused): the Rs 100 is kept as Ram's advance.
        assertStatus(deleteBill(x), 204);
        is(customerDue(ram.getId()), -100);
        assertThat(sharesOf(ram)).isEmpty();

        // His next bill takes it.
        long z = bill(ram.getId(), item(atta, 3)).path("id").asLong();
        is(billField(z, "paid_amount"), 100);
        is(billField(z, "due_amount"), 200);
        is(customerDue(ram.getId()), 200);
        assertThat(customerDue(ram.getId())).isEqualByComparingTo(activeBillsDue(ram.getId()));
        assertThat(sharesOf(ram)).containsOnlyKeys(z);
        is(sharesOf(ram).get(z), 100);
    }

    @Test
    void aBillByBillPayment_orOneOnACancelledBill_becomesTheCustomersLumpSum() throws Exception {
        long atta = product(firmA, "Atta", 100, 50, null);
        long w = bill(ram.getId(), item(atta, 1)).path("id").asLong();
        long v = bill(ram.getId(), item(atta, 5)).path("id").asLong();  // where it goes
        MvcResult paid = call(owner, firmA, post("/api/v1/customers/" + ram.getId() + "/payments"),
                Map.of("amount", 50, "paymentMode", "CASH", "allocation", "BILL_BY_BILL", "billId", w));
        assertThat(paid.getResponse().getStatus()).as(error(paid)).isIn(200, 201);

        // Moved to Shyam (1 Nov 2026: no longer refused): Shyam owes all of it, Ram's Rs 50 pays his other bill.
        assertStatus(edit(w, shyam.getId(), item(atta, 1)), 200);
        is(billField(w, "paid_amount"), 0);
        is(customerDue(shyam.getId()), 100);
        is(billField(v, "paid_amount"), 50);
        is(customerDue(ram.getId()), 450);
        assertThat(sharesOf(ram)).containsOnlyKeys(v);

        // Cancelled (since 1 Nov 2026, as a delete): it becomes Ram's lump sum as well, and pays his other
        // bill; deleted after, nothing moves twice.
        long u = bill(ram.getId(), item(atta, 2)).path("id").asLong();
        MvcResult onU = call(owner, firmA, post("/api/v1/customers/" + ram.getId() + "/payments"),
                Map.of("amount", 50, "paymentMode", "CASH", "allocation", "BILL_BY_BILL", "billId", u));
        assertThat(onU.getResponse().getStatus()).as(error(onU)).isIn(200, 201);
        assertStatus(call(owner, firmA, patch("/api/v1/bills/" + u + "/cancel")), 200);
        is(billField(u, "paid_amount"), 0);
        is(billField(v, "paid_amount"), 100);
        is(customerDue(ram.getId()), 400);
        assertThat(sharesOf(ram)).containsOnlyKeys(v);
        assertStatus(deleteBill(u), 204);
        is(billField(v, "paid_amount"), 100);
        is(customerDue(ram.getId()), 400);
        assertThat(customerDue(ram.getId())).isEqualByComparingTo(activeBillsDue(ram.getId()));
    }

    // ───────────────────────────────────────────────────────────── B-M4 ──

    @Test
    void returnsTransfersAndAnEditsCollection_areSavedOnce_whenRetried() throws Exception {
        long atta = product(firmA, "Atta", 100, 50, null);

        // A return.
        JsonNode b = bill(ram.getId(), item(atta, 4));
        long billId = b.path("id").asLong();
        long line = b.path("items").get(0).path("id").asLong();
        Map<String, Object> ret = Map.of("items", List.of(Map.of("billItemId", line, "quantity", 1)), "clientRequestId", id());
        assertStatus(call(owner, firmA, post("/api/v1/bills/" + billId + "/returns"), ret), 201);
        assertStatus(call(owner, firmA, post("/api/v1/bills/" + billId + "/returns"), ret), 201);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sale_returns WHERE bill_id = ?", Integer.class, billId)).isEqualTo(1);
        assertThat(stock(atta)).isEqualTo(47);
        is(customerDue(ram.getId()), 300);

        // A stock transfer.
        long g2 = godown("Godown 2");
        Map<String, Object> move = Map.of("fromWarehouseId", mainGodown(), "toWarehouseId", g2,
                "items", List.of(Map.of("productId", atta, "quantity", 5)), "clientRequestId", id());
        assertStatus(call(owner, firmA, post("/api/v1/inventory/transfer"), move), 204);
        assertStatus(call(owner, firmA, post("/api/v1/inventory/transfer"), move), 204);
        is(in(atta, g2), 5);
        is(in(atta, mainGodown()), 42);


        // The amount collected with a bill edit.
        long other = bill(ram.getId(), item(atta, 1)).path("id").asLong();
        Map<String, Object> edit = Map.of("customerId", ram.getId(), "items", List.of(item(atta, 1)),
                "paidAmount", 40, "paymentMode", "CASH", "clientRequestId", id());
        assertStatus(call(owner, firmA, put("/api/v1/bills/" + other), edit), 200);
        MvcResult retried = call(owner, firmA, put("/api/v1/bills/" + other), edit);
        assertStatus(retried, 200);
        is(body(retried).path("paidAmount").decimalValue(), 40);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM payments WHERE bill_id = ?", Integer.class, other)).isEqualTo(1);
        is(billField(other, "paid_amount"), 40);
        is(customerDue(ram.getId()), 360);
    }

    // ──────────────────────────────────────────────────── B-M10 and B-M11 ──

    @Test
    void anEdit_keepsEachLineOfAProductInItsOwnGodown() throws Exception {
        long g2 = godown("Godown 2");
        long rice = product(firmA, "Rice", 60, 20, null);
        transfer(rice, mainGodown(), g2, 17);                            // Main 3, G2 17
        JsonNode b = bill(ram.getId(), item(rice, 3, 60, false), item(rice, 3, 55, false));
        long id = b.path("id").asLong();
        is(in(rice, mainGodown()), 0);                                   // the first line from Main
        is(in(rice, g2), 14);                                            // the second from G2
        transfer(rice, g2, mainGodown(), 10);                            // Main 10, G2 4: Main could hold both now

        assertStatus(edit(id, ram.getId(), item(rice, 3, 60, false), item(rice, 3, 55, false)), 200);
        is(in(rice, mainGodown()), 10);                                  // nothing moved
        is(in(rice, g2), 4);
        assertThat(jdbc.queryForList("SELECT warehouse_id FROM bill_items WHERE bill_id = ? ORDER BY unit_price", Long.class, id))
                .containsExactly(g2, mainGodown());
    }

    // ───────────────────────────────────── S-M21, B-L4, S-M20, B-L5, S-L5 ──

    @Test
    void money_hasAtMostTwoDecimals() throws Exception {
        long atta = product(firmA, "Atta", 100, 50, null);
        long id = bill(ram.getId(), item(atta, 1)).path("id").asLong();
        MvcResult paise = call(owner, firmA, post("/api/v1/bills/" + id + "/payments"),
                Map.of("amount", new BigDecimal("10.005"), "paymentMode", "CASH"));
        assertStatus(paise, 400);
        assertThat(error(paise)).contains("at most 2 decimals");
        assertStatus(call(owner, firmA, post("/api/v1/customers/" + ram.getId() + "/payments"),
                Map.of("amount", new BigDecimal("1.001"), "paymentMode", "CASH")), 400);
        Map<String, Object> billPaid = new HashMap<>(Map.of("customerId", ram.getId(), "items", List.of(item(atta, 1)),
                "paidAmount", new BigDecimal("0.125"), "paymentMode", "CASH"));
        assertStatus(call(owner, firmA, post("/api/v1/bills"), billPaid), 400);
        // Trailing zeros are fine.
        assertStatus(call(owner, firmA, post("/api/v1/bills/" + id + "/payments"),
                Map.of("amount", new BigDecimal("10.500"), "paymentMode", "CASH")), 201);
        is(billField(id, "paid_amount"), 10.5);
        is(customerDue(ram.getId()), 89.5);
    }

    @Test
    void stockNeverGoesIntoADeactivatedGodown() throws Exception {
        long g2 = godown("Godown 2");
        long atta = product(firmA, "Atta", 100, 50, null);
        transfer(atta, mainGodown(), g2, 50);                            // all of it in G2
        long id = bill(ram.getId(), item(atta, 50)).path("id").asLong(); // out of G2: G2 now holds none
        assertStatus(call(owner, firmA, patch("/api/v1/warehouses/" + g2 + "/active"), Map.of("active", false)), 200);

        MvcResult cancelled = call(owner, firmA, patch("/api/v1/bills/" + id + "/cancel"));
        assertStatus(cancelled, 400);
        assertThat(error(cancelled)).contains("deactivated");
        is(in(atta, g2), 0);
        assertStatus(call(owner, firmA, patch("/api/v1/warehouses/" + g2 + "/active"), Map.of("active", true)), 200);
        assertStatus(call(owner, firmA, patch("/api/v1/bills/" + id + "/cancel")), 200);
        is(in(atta, g2), 50);
        MvcResult off = call(owner, firmA, patch("/api/v1/warehouses/" + g2 + "/active"), Map.of("active", false));
        assertStatus(off, 400);
        assertThat(error(off)).contains("still holds");
    }

}
