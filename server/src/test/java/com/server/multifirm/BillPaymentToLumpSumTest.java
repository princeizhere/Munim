package com.server.multifirm;

import tools.jackson.databind.JsonNode;
import com.server.model.Customer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MvcResult;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.Statement;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

/**
 * A bill moved to another customer or deleted (owner, 1 Nov 2026): "Sharma paid 2000 against a bill, and
 * we now want to either transfer that bill to Gupta or delete it. In both cases the 2000 must stay, but it
 * should no longer be tied to that bill. It should become a lump sum amount ... in Sharma's name."
 * Every payment of Sharma's on the bill (bill by bill, on the bill, at billing, a lump sum's share) comes
 * off it and becomes Sharma's lump sum: his other dues oldest first, the rest his advance, which his next
 * bill takes. The bill goes to Gupta with nothing paid. Nothing is refused and no money is lost.
 * A cancelled bill's payments go the same way when it's cancelled (owner, 1 Nov 2026), so a later delete
 * moves nothing twice.
 */
class BillPaymentToLumpSumTest extends VerifyFixtures {

    private Customer sharma, gupta;
    private long atta;   // Rs 100 each

    @BeforeEach
    void setUp() throws Exception {
        sharma = newCustomer(firmA, "Sharma");
        gupta = newCustomer(firmA, "Gupta");
        atta = product(firmA, "Atta", 100, 1000, null);
    }

    // ───────────────────────────────────────────────────────────── helpers ──

    private static Map<String, Object> atta(long product, int qty) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("productId", product);
        m.put("quantity", qty);
        return m;
    }

    /** A bill of {@code qty} Atta (Rs 100 each) for {@code c} (null: walk-in), {@code paid} of it paid at billing in cash. */
    private JsonNode bill(Customer c, int qty, long paid) throws Exception {
        Map<String, Object> req = new HashMap<>();
        if (c != null) req.put("customerId", c.getId());
        req.put("items", List.of(atta(atta, qty)));
        req.put("paidAmount", paid);
        if (paid > 0) req.put("paymentMode", "CASH");
        MvcResult r = call(owner, firmA, post("/api/v1/bills"), req);
        assertStatus(r, 201);
        return body(r);
    }

    private MvcResult moveTo(long billId, Customer to, int qty, long collected) throws Exception {
        Map<String, Object> req = new HashMap<>();
        if (to != null) req.put("customerId", to.getId());
        req.put("items", List.of(atta(atta, qty)));
        if (collected > 0) {
            req.put("paidAmount", collected);
            req.put("paymentMode", "CASH");
        }
        return call(owner, firmA, put("/api/v1/bills/" + billId), req);
    }

    private MvcResult deleteBill(long billId) throws Exception {
        return call(owner, firmA, delete("/api/v1/bills/" + billId), Map.of("reason", "Billed by mistake"));
    }

    private MvcResult pay(Customer c, long amount, String allocation, Long billId) throws Exception {
        Map<String, Object> req = new HashMap<>();
        req.put("amount", amount);
        req.put("paymentMode", "UPI");
        req.put("allocation", allocation);
        if (billId != null) req.put("billId", billId);
        return call(owner, firmA, post("/api/v1/customers/" + c.getId() + "/payments"), req);
    }

    private BigDecimal billField(long billId, String column) {
        return jdbc.queryForObject("SELECT " + column + " FROM bills WHERE id = ?", BigDecimal.class, billId);
    }

    private BigDecimal advanceOf(Customer c) {
        return jdbc.queryForObject("SELECT COALESCE(SUM(unapplied), 0) FROM customer_payments WHERE customer_id = ?",
                BigDecimal.class, c.getId());
    }

    private BigDecimal moneyOf(Customer c) {
        return jdbc.queryForObject("SELECT COALESCE(SUM(amount), 0) FROM customer_payments WHERE customer_id = ?",
                BigDecimal.class, c.getId());
    }

    private static void is(BigDecimal actual, double expected) {
        assertThat(actual).isEqualByComparingTo(BigDecimal.valueOf(expected));
    }

    /**
     * The books agree: the balance is the open bills' and opening dues' dues less the advance; each of
     * the customer's payments is all on bills, opening dues or advance; each bill's paid amount is its
     * payments and its due what's left.
     */
    private void booksAgree(Customer c) {
        BigDecimal dues = activeBillsDue(c.getId()).add(jdbc.queryForObject(
                "SELECT COALESCE(SUM(due_amount), 0) FROM customer_opening_dues WHERE customer_id = ?", BigDecimal.class, c.getId()));
        assertThat(customerDue(c.getId())).as("balance = dues - advance").isEqualByComparingTo(dues.subtract(advanceOf(c)));
        List<Map<String, Object>> off = jdbc.queryForList("""
                SELECT cp.id, cp.amount, cp.unapplied,
                       COALESCE((SELECT SUM(p.amount) FROM payments p WHERE p.customer_payment_id = cp.id), 0)
                     + COALESCE((SELECT SUM(o.amount) FROM opening_due_payments o WHERE o.customer_payment_id = cp.id), 0) AS placed
                  FROM customer_payments cp WHERE cp.customer_id = ?""", c.getId());
        for (Map<String, Object> r : off) {
            BigDecimal placed = ((BigDecimal) r.get("placed")).add((BigDecimal) r.get("unapplied"));
            assertThat(placed).as("payment %s placed in full", r.get("id")).isEqualByComparingTo((BigDecimal) r.get("amount"));
        }
        assertThat(jdbc.queryForObject("""
                SELECT COUNT(*) FROM bills b WHERE b.customer_id = ? AND (b.paid_amount <>
                       COALESCE((SELECT SUM(p.amount) FROM payments p WHERE p.bill_id = b.id), 0)
                    OR (b.status = 'ACTIVE' AND b.due_amount <> b.total_amount - b.paid_amount))""", Integer.class, c.getId()))
                .as("bills whose paid and due don't match their payments").isZero();
    }

    private JsonNode history(Customer c) throws Exception {
        return body(call(owner, firmA, GET("/api/v1/customers/" + c.getId() + "/payments")));
    }

    private List<String> kinds(JsonNode payment) {
        List<String> out = new ArrayList<>();
        payment.path("paidTo").forEach(p -> out.add(p.path("kind").asString() + ":" + p.path("amount").decimalValue().intValue()));
        return out;
    }

    private String movedEntry(Customer c) {
        return jdbc.queryForList("SELECT details FROM audit_log WHERE action = 'CUSTOMER_PAYMENT_MOVED' AND entity_type = 'CUSTOMER'"
                + " AND entity_id = ? ORDER BY id DESC", String.class, c.getId()).stream().findFirst().orElse(null);
    }

    // ───────────────────────────────────────────────────────────── moved ──

    @Test
    void billByBill2000_onSharmas5000Bill_movedToGupta_becomesSharmasLumpSum() throws Exception {
        long older = bill(sharma, 10, 0).path("id").asLong();                 // Rs 1,000, the older bill
        JsonNode x = bill(sharma, 50, 0);                                     // Rs 5,000
        long xId = x.path("id").asLong();
        String number = x.path("billNumber").asString();
        assertThat(pay(sharma, 2000, "BILL_BY_BILL", xId).getResponse().getStatus()).isIn(200, 201);
        is(customerDue(sharma.getId()), 4000);

        assertStatus(moveTo(xId, gupta, 50, 0), 200);

        // Gupta owes the whole bill; nothing of Sharma's is on it.
        is(billField(xId, "paid_amount"), 0);
        is(billField(xId, "due_amount"), 5000);
        is(customerDue(gupta.getId()), 5000);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM payments WHERE bill_id = ?", Integer.class, xId)).isZero();
        // Sharma's Rs 2,000 cleared his older bill; the other Rs 1,000 is his advance.
        is(billField(older, "paid_amount"), 1000);
        is(billField(older, "due_amount"), 0);
        is(advanceOf(sharma), 1000);
        is(customerDue(sharma.getId()), -1000);
        is(moneyOf(sharma), 2000);
        booksAgree(sharma);
        booksAgree(gupta);

        // Payment History: one lump sum, its amount and day as paid, saying where it came from.
        JsonNode payments = history(sharma);
        assertThat(payments).hasSize(1);
        JsonNode p = payments.get(0);
        assertThat(p.path("allocation").asString()).isEqualTo("LUMP_SUM");
        is(p.path("amount").decimalValue(), 2000);
        assertThat(p.path("paymentMode").asString()).isEqualTo("UPI");
        assertThat(p.path("notes").asString()).contains("Moved from bill " + number, "bill moved to " + gupta.getName());
        assertThat(kinds(p)).containsExactly("BILL:1000", "ADVANCE:1000");
        assertThat(history(gupta)).isEmpty();

        // The log: on Sharma, on Gupta, and on the bill.
        assertThat(movedEntry(sharma)).isEqualTo("Rs 2,000 from bill " + number + " moved to " + sharma.getName()
                + "'s lump sum: bill moved to " + gupta.getName());
        assertThat(movedEntry(gupta)).contains("Bill " + number + " moved to " + gupta.getName(), "stays with " + sharma.getName());
        String edited = jdbc.queryForObject("SELECT changes FROM audit_log WHERE action = 'BILL_EDITED' AND entity_id = ?",
                String.class, xId);
        assertThat(edited).contains("Payment moved", "Rs 2,000 to " + sharma.getName() + "'s lump sum", "Rs 1,000 kept as advance");
        JsonNode changes = body(call(owner, firmA, GET("/api/v1/customers/" + sharma.getId() + "/history"))).path("history");
        assertThat(changes.toString()).contains("CUSTOMER_PAYMENT_MOVED", "kept as advance");

        // Customers page: Gupta owes Rs 5,000; Sharma owes nothing (his advance isn't taken off).
        JsonNode summary = body(call(owner, firmA, GET("/api/v1/customers/summary?q=" + run)));
        is(summary.path("totalDue").decimalValue(), 5000);
        assertThat(summary.path("withDues").asLong()).isEqualTo(1);
        JsonNode list = body(call(owner, firmA, GET("/api/v1/customers?q=" + sharma.getName())));
        is(list.path("content").get(0).path("totalDue").decimalValue(), -1000);

        // A payment while he holds an advance is refused, saying so.
        MvcResult refused = pay(sharma, 100, "LUMP_SUM", null);
        assertStatus(refused, 400);
        assertThat(refused.getResponse().getContentAsString()).contains("owes nothing", "Rs 1,000 as advance");
    }

    @Test
    void deletedInsteadOfMoved_sameForSharma_andTheNumberIsNeverReused() throws Exception {
        long older = bill(sharma, 10, 0).path("id").asLong();
        JsonNode x = bill(sharma, 50, 0);
        long xId = x.path("id").asLong();
        assertThat(pay(sharma, 2000, "BILL_BY_BILL", xId).getResponse().getStatus()).isIn(200, 201);

        assertStatus(deleteBill(xId), 204);

        is(billField(older, "due_amount"), 0);
        is(advanceOf(sharma), 1000);
        is(customerDue(sharma.getId()), -1000);
        is(moneyOf(sharma), 2000);
        booksAgree(sharma);
        assertThat(history(sharma).get(0).path("notes").asString()).contains("bill deleted");
        assertThat(movedEntry(sharma)).endsWith("'s lump sum: bill deleted");
        // Deleted Bills still has it, with where its payment went.
        String deleted = jdbc.queryForObject("SELECT changes FROM audit_log WHERE action = 'BILL_DELETED' AND entity_id = ?",
                String.class, xId);
        assertThat(deleted).contains("Payment moved", "lump sum");
        JsonNode deletedBills = body(call(owner, firmA, GET("/api/v1/bills/deleted")));
        assertThat(deletedBills.toString()).contains(x.path("billNumber").asString());
        // The next bill has a new number.
        assertThat(bill(gupta, 1, 0).path("billNumber").asString()).isNotEqualTo(x.path("billNumber").asString());
    }

    @Test
    void paidAtBilling_movesToSharma_keepingItsDayModeAndWhoTookIt_theDayBookCountsItOnce() throws Exception {
        long xId = bill(sharma, 50, 2000).path("id").asLong();               // Rs 2,000 cash at billing
        is(customerDue(sharma.getId()), 3000);
        Map<String, Object> before = jdbc.queryForMap("SELECT paid_at, received_by FROM payments WHERE bill_id = ?", xId);

        assertStatus(moveTo(xId, gupta, 50, 0), 200);

        is(billField(xId, "paid_amount"), 0);
        is(customerDue(gupta.getId()), 5000);
        is(customerDue(sharma.getId()), -2000);                              // no other dues: all of it advance
        booksAgree(sharma);
        Map<String, Object> cp = jdbc.queryForMap("SELECT amount, payment_mode, paid_at, received_by, allocation, unapplied, notes"
                + " FROM customer_payments WHERE customer_id = ?", sharma.getId());
        is((BigDecimal) cp.get("amount"), 2000);
        is((BigDecimal) cp.get("unapplied"), 2000);
        assertThat(cp.get("payment_mode")).isEqualTo("CASH");
        assertThat(cp.get("allocation")).isEqualTo("LUMP_SUM");
        assertThat(cp.get("paid_at")).isEqualTo(before.get("paid_at"));
        assertThat(cp.get("received_by")).isEqualTo(before.get("received_by"));
        assertThat((String) cp.get("notes")).startsWith("Moved from bill ");
    }

    @Test
    void aLumpSumsShare_onTheMovedBill_movesToo_andWithNoOtherDuesIsAllAdvance() throws Exception {
        long older = bill(sharma, 10, 0).path("id").asLong();                 // Rs 1,000
        long xId = bill(sharma, 50, 0).path("id").asLong();                  // Rs 5,000
        assertThat(pay(sharma, 3000, "LUMP_SUM", null).getResponse().getStatus()).isIn(200, 201);   // 1,000 + 2,000 on X
        is(billField(xId, "paid_amount"), 2000);

        assertStatus(moveTo(xId, gupta, 50, 0), 200);

        is(billField(xId, "paid_amount"), 0);
        is(customerDue(gupta.getId()), 5000);
        is(billField(older, "paid_amount"), 1000);                           // still the payment's
        is(advanceOf(sharma), 2000);
        is(customerDue(sharma.getId()), -2000);
        is(moneyOf(sharma), 3000);
        booksAgree(sharma);
        JsonNode p = history(sharma).get(0);
        assertThat(kinds(p)).containsExactly("BILL:1000", "ADVANCE:2000");
        assertThat(p.path("notes").asString()).contains("Rs 2,000 moved from bill");
    }

    @Test
    void openingDues_takeItFirst_theUndatedOneOldest() throws Exception {
        jdbc.update("INSERT INTO customer_opening_dues (shop_id, customer_id, amount, due_amount, source, created_at)"
                + " VALUES (?, ?, 500, 500, 'TYPED', now())", firmA.getId(), sharma.getId());
        jdbc.update("UPDATE customers SET total_due = total_due + 500 WHERE id = ?", sharma.getId());
        long older = bill(sharma, 10, 0).path("id").asLong();
        long xId = bill(sharma, 50, 0).path("id").asLong();
        assertThat(pay(sharma, 2000, "BILL_BY_BILL", xId).getResponse().getStatus()).isIn(200, 201);

        assertStatus(moveTo(xId, gupta, 50, 0), 200);

        is(jdbc.queryForObject("SELECT due_amount FROM customer_opening_dues WHERE customer_id = ?", BigDecimal.class,
                sharma.getId()), 0);
        is(billField(older, "due_amount"), 0);
        is(advanceOf(sharma), 500);
        is(customerDue(sharma.getId()), -500);
        booksAgree(sharma);
        assertThat(kinds(history(sharma).get(0))).containsExactly("OPENING_DUE:500", "BILL:1000", "ADVANCE:500");
    }

    // ───────────────────────────────────────────────────────────── advance ──

    @Test
    void theAdvance_paysSharmasNextBill_andABillMovedToHim() throws Exception {
        long xId = bill(sharma, 50, 0).path("id").asLong();
        assertThat(pay(sharma, 2000, "BILL_BY_BILL", xId).getResponse().getStatus()).isIn(200, 201);
        assertStatus(deleteBill(xId), 204);
        is(customerDue(sharma.getId()), -2000);

        // His next bill, Rs 1,500 on credit: the advance pays it, and Rs 500 is left.
        JsonNode y = bill(sharma, 15, 0);
        long yId = y.path("id").asLong();
        is(y.path("paidAmount").decimalValue(), 1500);
        is(y.path("dueAmount").decimalValue(), 0);
        assertThat(y.path("payments")).hasSize(1);
        assertThat(y.path("payments").get(0).path("notes").asString()).startsWith("Paid from advance");
        is(advanceOf(sharma), 500);
        is(customerDue(sharma.getId()), -500);
        booksAgree(sharma);
        String made = jdbc.queryForObject("SELECT changes FROM audit_log WHERE action = 'BILL_CREATED' AND entity_id = ?",
                String.class, yId);
        assertThat(made).contains("From advance", "Rs 1,500 on bill " + y.path("billNumber").asString());

        // A bill of Gupta's moved to him (Rs 800): the last Rs 500 pays it, he owes Rs 300.
        long zId = bill(gupta, 8, 0).path("id").asLong();
        assertStatus(moveTo(zId, sharma, 8, 0), 200);
        is(billField(zId, "paid_amount"), 500);
        is(billField(zId, "due_amount"), 300);
        is(advanceOf(sharma), 0);
        is(customerDue(sharma.getId()), 300);
        is(customerDue(gupta.getId()), 0);
        booksAgree(sharma);
        booksAgree(gupta);
        assertThat(kinds(history(sharma).get(0))).containsExactly("BILL:1500", "BILL:500");
    }

    @Test
    void openingDuesRaisedOrImportedLater_arePaidFromTheAdvance() throws Exception {
        jdbc.update("INSERT INTO customer_opening_dues (shop_id, customer_id, amount, due_amount, source, created_at)"
                + " VALUES (?, ?, 500, 500, 'TYPED', now())", firmA.getId(), sharma.getId());
        jdbc.update("UPDATE customers SET total_due = total_due + 500 WHERE id = ?", sharma.getId());
        assertThat(pay(sharma, 500, "LUMP_SUM", null).getResponse().getStatus()).isIn(200, 201);   // paid off
        long xId = bill(sharma, 50, 0).path("id").asLong();
        assertThat(pay(sharma, 2000, "BILL_BY_BILL", xId).getResponse().getStatus()).isIn(200, 201);
        assertStatus(deleteBill(xId), 204);
        is(customerDue(sharma.getId()), -2000);
        long od = jdbc.queryForObject("SELECT id FROM customer_opening_dues WHERE customer_id = ?", Long.class, sharma.getId());

        // Corrected up to Rs 800: the Rs 300 more is paid from the advance.
        assertStatus(call(owner, firmA, put("/api/v1/customers/" + sharma.getId() + "/opening-dues/" + od), Map.of("amount", 800)), 200);
        is(jdbc.queryForObject("SELECT due_amount FROM customer_opening_dues WHERE id = ?", BigDecimal.class, od), 0);
        is(advanceOf(sharma), 1700);
        is(customerDue(sharma.getId()), -1700);
        booksAgree(sharma);

        // A paper bill of Rs 1,000 imported for him: paid from it too.
        MvcResult imported = call(owner, firmA, post("/api/v1/customers/opening-dues"),
                Map.of("lines", List.of(Map.of("customerId", sharma.getId(), "amount", 1000, "source", "TYPED"))));
        assertThat(imported.getResponse().getStatus()).as(imported.getResponse().getContentAsString()).isIn(200, 201);
        is(advanceOf(sharma), 700);
        is(customerDue(sharma.getId()), -700);
        booksAgree(sharma);
    }

    @Test
    void aBillPaidOnItsPanel_movedToWalkIn_staysSharmas_theWalkInPaysAgain() throws Exception {
        long xId = bill(sharma, 50, 0).path("id").asLong();
        assertStatus(call(owner, firmA, post("/api/v1/bills/" + xId + "/payments"), Map.of("amount", 2000, "paymentMode", "CASH")), 201);

        // A walk-in keeps no due: refused until the bill is paid in full with the edit.
        MvcResult unpaid = moveTo(xId, null, 50, 0);
        assertStatus(unpaid, 400);
        assertThat(unpaid.getResponse().getContentAsString()).contains("Select a customer to keep Rs 5000");
        is(billField(xId, "paid_amount"), 2000);
        is(customerDue(sharma.getId()), 3000);

        assertStatus(moveTo(xId, null, 50, 5000), 200);
        is(billField(xId, "paid_amount"), 5000);
        is(billField(xId, "due_amount"), 0);
        is(customerDue(sharma.getId()), -2000);
        booksAgree(sharma);
        assertThat(history(sharma).get(0).path("notes").asString()).contains("bill moved to walk-in");
    }

    @Test
    void aCancelledBillsPayment_becomesSharmasWhenTheBillIsCancelled_andNothingMovesTwiceOnADelete() throws Exception {
        long xId = bill(sharma, 50, 0).path("id").asLong();
        assertThat(pay(sharma, 2000, "BILL_BY_BILL", xId).getResponse().getStatus()).isIn(200, 201);
        assertStatus(call(owner, firmA, patch("/api/v1/bills/" + xId + "/cancel")), 200);
        // Cancelled (since 1 Nov 2026, as a delete): its due is off Sharma, and the Rs 2,000 comes off the
        // bill and becomes his lump sum; with nothing else to pay, all of it is his advance.
        is(billField(xId, "paid_amount"), 0);
        is(customerDue(sharma.getId()), -2000);
        is(advanceOf(sharma), 2000);
        booksAgree(sharma);
        assertThat(history(sharma).get(0).path("notes").asString()).contains("bill cancelled");

        // Deleted after: the money moved when it was cancelled, so nothing moves again.
        assertStatus(deleteBill(xId), 204);
        is(customerDue(sharma.getId()), -2000);
        is(advanceOf(sharma), 2000);
        is(moneyOf(sharma), 2000);
        booksAgree(sharma);
    }

    @Test
    void aDeletedBillsRefund_comesOffWhatStaysSharmas() throws Exception {
        JsonNode x = bill(sharma, 50, 5000);                                 // paid in full at billing
        long xId = x.path("id").asLong();
        long line = x.path("items").get(0).path("id").asLong();
        assertStatus(call(owner, firmA, post("/api/v1/bills/" + xId + "/returns"), Map.of(
                "items", List.of(Map.of("billItemId", line, "quantity", 3)), "refundMode", "CASH")), 201);
        is(billField(xId, "refunded_amount"), 300);

        assertStatus(deleteBill(xId), 204);
        is(customerDue(sharma.getId()), -4700);
        is(moneyOf(sharma), 4700);
        booksAgree(sharma);
    }

    @Test
    void aWalkInBillsPayment_goesWithIt_asBefore() throws Exception {
        long xId = bill(null, 5, 500).path("id").asLong();
        assertStatus(deleteBill(xId), 204);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM payments WHERE bill_id = ?", Integer.class, xId)).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM customer_payments cp JOIN customers c ON c.id = cp.customer_id"
                + " WHERE c.shop_id = ?", Integer.class, firmA.getId())).isZero();
    }

    // ───────────────────────────────────────────────────────────── at once ──

    /**
     * Sharma pays Rs 1,000 as a lump sum while his Rs 5,000 bill (Rs 2,000 paid on it) goes to Gupta. Both
     * lock Sharma first, so one waits: either the payment clears his older bill and the Rs 2,000 becomes
     * advance, or the Rs 2,000 clears it (Rs 1,000 advance) and the payment is refused. Never both on it.
     */
    @Test
    void aPaymentAndAMove_atOnce_neverPlaceMoneyTwiceOrLoseIt() throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            for (int round = 0; round < 6; round++) {
                Customer s = newCustomer(firmA, "Sharma");
                Customer g = newCustomer(firmA, "Gupta");
                bill(s, 10, 0);
                long xId = bill(s, 50, 0).path("id").asLong();
                assertThat(pay(s, 2000, "BILL_BY_BILL", xId).getResponse().getStatus()).isIn(200, 201);
                Map<String, Object> lump = Map.of("amount", 1000, "paymentMode", "CASH", "allocation", "LUMP_SUM");
                Future<MvcResult> paid, moved;
                if (round % 2 == 0) {
                    CountDownLatch go = new CountDownLatch(1);
                    paid = pool.submit(() -> { go.await(); return call(owner, firmA, post("/api/v1/customers/" + s.getId() + "/payments"), lump); });
                    moved = pool.submit(() -> { go.await(); return moveTo(xId, g, 50, 0); });
                    go.countDown();
                } else {
                    // Forced: both queue behind Sharma's row, held here, then go together.
                    try (Connection hold = jdbc.getDataSource().getConnection(); Statement st = hold.createStatement()) {
                        hold.setAutoCommit(false);
                        st.execute("SELECT 1 FROM customers WHERE id = " + s.getId() + " FOR UPDATE");
                        paid = pool.submit(() -> call(owner, firmA, post("/api/v1/customers/" + s.getId() + "/payments"), lump));
                        moved = pool.submit(() -> moveTo(xId, g, 50, 0));
                        long end = System.currentTimeMillis() + 20_000;
                        while (lockWaiters() < 2 && System.currentTimeMillis() < end) Thread.sleep(20);
                        hold.commit();
                    }
                }
                int payStatus = paid.get().getResponse().getStatus();
                assertStatus(moved.get(), 200);
                assertThat(payStatus).as(paid.get().getResponse().getContentAsString()).isIn(200, 201, 400);
                boolean paymentTaken = payStatus != 400;
                is(customerDue(g.getId()), 5000);
                is(billField(xId, "paid_amount"), 0);
                is(moneyOf(s), paymentTaken ? 3000 : 2000);
                is(customerDue(s.getId()), paymentTaken ? -2000 : -1000);
                booksAgree(s);
                booksAgree(g);
            }
        } finally {
            pool.shutdownNow();
        }
    }

    private int lockWaiters() {
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM pg_stat_activity WHERE datname = current_database()"
                + " AND wait_event_type = 'Lock'", Integer.class);
        return n != null ? n : 0;
    }
}
