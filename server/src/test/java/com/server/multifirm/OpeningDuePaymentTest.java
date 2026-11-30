package com.server.multifirm;

import tools.jackson.databind.JsonNode;
import com.server.model.Customer;
import com.server.model.Shop;
import com.server.util.BusinessZone;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MvcResult;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * Payments on the Customers page once dues come in bill by bill (27 Oct 2026). Opening dues
 * (paper bills from Import Dues) join the customer's bills:
 * <ul>
 *   <li><b>Lump sum</b> clears them oldest first, an opening due with no date before any dated
 *       one; each one it covers is cleared, the next is part-paid, and nothing goes further except
 *       onto an old balance no bill or opening due carries.</li>
 *   <li><b>Bill by bill</b> pays the one picked, or the one whose due is exactly the amount (the
 *       oldest of several); an amount that matches none is refused, never spread.</li>
 * </ul>
 * The payment keeps how it was entered and which bills and opening dues it paid; the Dues
 * report ages opening dues by their date (none: 60+ days) and agrees with the customer's total.
 * A payment for an earlier day (29 Oct 2026) is dated that day on the opening dues it pays. Bill by
 * bill can't be from before the one it pays; a lump sum may reach a newer one (30 Oct 2026), its
 * row on it dated noon of that one's date.
 */
class OpeningDuePaymentTest extends VerifyFixtures {

    private final LocalDate today = LocalDate.now();

    /**
     * Saves opening dues for the customer (as Import Dues does) and returns their ids, in the order
     * given. Each is given as the number written on the paper, its date and amount; Munim numbers it.
     */
    private List<Long> openingDues(Shop firm, long customerId, Object... refDateAmount) throws Exception {
        List<Map<String, Object>> lines = new ArrayList<>();
        for (int i = 0; i < refDateAmount.length; i += 3) {
            Map<String, Object> m = new HashMap<>();
            m.put("customerId", customerId);
            m.put("writtenRef", refDateAmount[i]);
            m.put("billDate", refDateAmount[i + 1] != null ? refDateAmount[i + 1].toString() : null);
            m.put("amount", refDateAmount[i + 2]);
            m.put("source", "PHOTO");
            lines.add(m);
        }
        assertStatus(call(owner, firm, post("/api/v1/customers/opening-dues"), Map.of("lines", lines)), 201);
        List<Long> ids = new ArrayList<>();
        for (int i = 0; i < refDateAmount.length; i += 3) {
            ids.add(jdbc.queryForObject("SELECT id FROM customer_opening_dues WHERE customer_id = ? AND written_ref IS NOT DISTINCT FROM ?"
                    + " AND amount = ? ORDER BY id DESC LIMIT 1", Long.class, customerId, refDateAmount[i],
                    new BigDecimal(refDateAmount[i + 2].toString())));
        }
        return ids;
    }

    private BigDecimal openingDue(long id) {
        return jdbc.queryForObject("SELECT due_amount FROM customer_opening_dues WHERE id = ?", BigDecimal.class, id);
    }

    /** Munim's number for the opening due (OD-…). */
    private String number(long id) {
        return jdbc.queryForObject("SELECT reference FROM customer_opening_dues WHERE id = ?", String.class, id);
    }

    private BigDecimal billDue(long id) {
        return jdbc.queryForObject("SELECT due_amount FROM bills WHERE id = ?", BigDecimal.class, id);
    }

    /** A Rs {@code price} bill on credit, made {@code daysAgo} days ago. */
    private JsonNode bill(Shop firm, long customerId, long price, int daysAgo) throws Exception {
        JsonNode b = dueBill(firm, customerId, product(firm, "Item", price, 10, null), 1);
        jdbc.update("UPDATE bills SET created_at = now() - make_interval(days => ?) WHERE id = ?", daysAgo, b.path("id").asLong());
        return b;
    }

    private MvcResult pay(Shop firm, long customerId, long amount, String allocation, Map<String, Object> extra) throws Exception {
        Map<String, Object> req = new HashMap<>(extra);
        req.put("amount", amount);
        req.put("paymentMode", "CASH");
        if (allocation != null) req.put("allocation", allocation);
        return call(owner, firm, post("/api/v1/customers/" + customerId + "/payments"), req);
    }

    private JsonNode paid(Shop firm, long customerId, long amount, String allocation, Map<String, Object> extra) throws Exception {
        MvcResult r = pay(firm, customerId, amount, allocation, extra);
        assertStatus(r, 200);
        return body(r);
    }

    /** What the customer still owes on, bill by bill: the balance must always equal this (plus an old lump balance). */
    private BigDecimal open(long customerId) {
        return activeBillsDue(customerId).add(jdbc.queryForObject(
                "SELECT COALESCE(SUM(due_amount), 0) FROM customer_opening_dues WHERE customer_id = ?", BigDecimal.class, customerId));
    }

    @Test
    void lumpSum_clearsTheOlderOpeningDue_partPaysTheNext_andGoesNoFurther() throws Exception {
        Customer c = newCustomer(firmA, "Sharma");
        List<Long> dues = openingDues(firmA, c.getId(), "112", today.minusDays(55), 6000, "140", today.minusDays(42), 7000);
        long billId = bill(firmA, c.getId(), 5000, 0).path("id").asLong();
        assertThat(customerDue(c.getId())).isEqualByComparingTo("18000");

        JsonNode p = paid(firmA, c.getId(), 10000, null, Map.of());   // no choice sent: lump sum, as before
        assertThat(openingDue(dues.get(0))).isEqualByComparingTo("0");
        assertThat(openingDue(dues.get(1))).isEqualByComparingTo("3000");
        assertThat(billDue(billId)).as("nothing carries past the part-paid one").isEqualByComparingTo("5000");
        assertThat(customerDue(c.getId())).isEqualByComparingTo("8000").isEqualByComparingTo(open(c.getId()));

        assertThat(p.path("allocation").asString()).isEqualTo("LUMP_SUM");
        assertThat(p.path("paidTo")).hasSize(2);
        assertThat(p.path("paidTo").get(0).path("reference").asString()).isEqualTo(number(dues.get(0))).startsWith("OD-");
        assertThat(p.path("paidTo").get(0).path("cleared").asBoolean()).isTrue();
        assertThat(p.path("paidTo").get(1).path("amount").decimalValue()).isEqualByComparingTo("4000");
        assertThat(p.path("paidTo").get(1).path("cleared").asBoolean()).isFalse();
        // Which opening dues the payment paid is recorded, like a bill's payment rows.
        long paymentId = p.path("id").asLong();
        assertThat(jdbc.queryForList("SELECT opening_due_id, amount FROM opening_due_payments WHERE customer_payment_id = ? ORDER BY id",
                paymentId)).extracting(m -> ((Number) m.get("opening_due_id")).longValue() + ":" + ((BigDecimal) m.get("amount")).intValue())
                .containsExactly(dues.get(0) + ":6000", dues.get(1) + ":4000");
        assertThat(jdbc.queryForObject("SELECT allocation FROM customer_payments WHERE id = ?", String.class, paymentId)).isEqualTo("LUMP_SUM");

        // The history shows how it was entered and what it paid.
        JsonNode history = body(call(owner, firmA, GET("/api/v1/customers/" + c.getId() + "/payments"))).get(0);
        assertThat(history.path("allocation").asString()).isEqualTo("LUMP_SUM");
        assertThat(history.path("paidTo").get(0).path("cleared").asBoolean()).isTrue();
        assertThat(history.path("paidTo").get(1).path("cleared").asBoolean()).isFalse();
    }

    @Test
    void lumpSum_takesAnUndatedOpeningDueFirst_thenBillsAndOpeningDuesByDate() throws Exception {
        // The worked example: undated 6,000; a bill of 3,000 from 20 days ago; 7,000 dated 10 days ago.
        Customer c = newCustomer(firmA, "Gupta");
        List<Long> dues = openingDues(firmA, c.getId(), "C", today.minusDays(10), 7000, "A", null, 6000);
        long billId = bill(firmA, c.getId(), 3000, 20).path("id").asLong();

        JsonNode p = paid(firmA, c.getId(), 10000, "LUMP_SUM", Map.of());
        assertThat(openingDue(dues.get(1))).as("no date: the oldest").isEqualByComparingTo("0");
        assertThat(billDue(billId)).isEqualByComparingTo("0");
        assertThat(openingDue(dues.get(0))).isEqualByComparingTo("6000");
        assertThat(customerDue(c.getId())).isEqualByComparingTo("6000").isEqualByComparingTo(open(c.getId()));
        assertThat(p.path("paidTo")).extracting(n -> n.path("kind").asString() + " " + n.path("amount").decimalValue().intValue())
                .containsExactly("OPENING_DUE 6000", "BILL 3000", "OPENING_DUE 1000");
        // The bill's share is a payment row on the bill, linked to the customer payment.
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM payments WHERE bill_id = ? AND customer_payment_id = ?",
                Integer.class, billId, p.path("id").asLong())).isEqualTo(1);
    }

    @Test
    void lumpSum_stillSplitsBillsAsBefore_andOnlyAnOldLumpBalanceTakesTheRest() throws Exception {
        Customer c = newCustomer(firmA, "Bills only");
        long older = bill(firmA, c.getId(), 6000, 5).path("id").asLong();
        long newer = bill(firmA, c.getId(), 7000, 1).path("id").asLong();
        paid(firmA, c.getId(), 10000, "LUMP_SUM", Map.of());
        assertThat(billDue(older)).isEqualByComparingTo("0");
        assertThat(billDue(newer)).isEqualByComparingTo("3000");

        // An old lump balance no bill or opening due carries (e.g. typed before Import Dues).
        Customer old = newCustomer(firmA, "Old balance");
        List<Long> due = openingDues(firmA, old.getId(), "9", today.minusDays(3), 1000);
        jdbc.update("UPDATE customers SET total_due = total_due + 2000 WHERE id = ?", old.getId());
        assertStatus(pay(firmA, old.getId(), 3500, "LUMP_SUM", Map.of()), 400);    // more than the total due
        JsonNode p = paid(firmA, old.getId(), 2500, "LUMP_SUM", Map.of());
        assertThat(openingDue(due.get(0))).isEqualByComparingTo("0");
        assertThat(customerDue(old.getId())).isEqualByComparingTo("500");
        assertThat(p.path("paidTo").get(1).path("kind").asString()).isEqualTo("BALANCE");
        assertThat(p.path("paidTo").get(1).path("amount").decimalValue()).isEqualByComparingTo("1500");
        // A lump sum can't be pointed at one bill.
        assertStatus(pay(firmA, c.getId(), 100, "LUMP_SUM", Map.of("billId", newer)), 400);
    }

    @Test
    void billByBill_aBareAmount_clearsTheOldestBillWithExactlyThatDue() throws Exception {
        Customer c = newCustomer(firmA, "Two bills");
        JsonNode older = bill(firmA, c.getId(), 5000, 7);
        long newer = bill(firmA, c.getId(), 5000, 2).path("id").asLong();
        List<Long> due = openingDues(firmA, c.getId(), "1", null, 4000);   // older still, but not Rs 5,000

        JsonNode p = paid(firmA, c.getId(), 5000, "BILL_BY_BILL", Map.of());
        assertThat(billDue(older.path("id").asLong())).isEqualByComparingTo("0");
        assertThat(billDue(newer)).isEqualByComparingTo("5000");
        assertThat(openingDue(due.get(0))).as("never spread oldest first").isEqualByComparingTo("4000");
        assertThat(p.path("allocation").asString()).isEqualTo("BILL_BY_BILL");
        assertThat(p.path("paidTo")).hasSize(1);
        assertThat(p.path("paidTo").get(0).path("reference").asString()).isEqualTo(older.path("billNumber").asString());
        assertThat(p.path("paidTo").get(0).path("cleared").asBoolean()).isTrue();
        assertThat(customerDue(c.getId())).isEqualByComparingTo("9000").isEqualByComparingTo(open(c.getId()));
        assertThat(jdbc.queryForObject("SELECT allocation FROM customer_payments WHERE id = ?", String.class,
                p.path("id").asLong())).isEqualTo("BILL_BY_BILL");
        assertThat(jdbc.queryForObject("SELECT details FROM audit_log WHERE shop_id = ? AND action = 'CUSTOMER_PAYMENT'"
                + " ORDER BY id DESC LIMIT 1", String.class, firmA.getId())).isEqualTo("Rs 5,000 Cash · bill by bill · " + c.getName());

        // An exact opening due matches too.
        paid(firmA, c.getId(), 4000, "BILL_BY_BILL", Map.of());
        assertThat(openingDue(due.get(0))).isEqualByComparingTo("0");
        JsonNode history = body(call(owner, firmA, GET("/api/v1/customers/" + c.getId() + "/payments")));
        assertThat(history).extracting(h -> h.path("allocation").asString()).containsOnly("BILL_BY_BILL");
    }

    @Test
    void billByBill_anAmountMatchingNothing_isRefused_andNothingChanges() throws Exception {
        Customer c = newCustomer(firmA, "No match");
        bill(firmA, c.getId(), 5000, 3);
        openingDues(firmA, c.getId(), "1", today.minusDays(9), 7000);
        MvcResult r = pay(firmA, c.getId(), 4500, "BILL_BY_BILL", Map.of());
        assertStatus(r, 400);
        assertThat(body(r).path("error").asString()).isEqualTo("No bill or opening due of " + c.getName()
                + " has exactly Rs 4,500 due. Pick the bill, or pay it as a lump sum.");
        assertThat(customerDue(c.getId())).isEqualByComparingTo("12000");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM customer_payments WHERE customer_id = ?", Integer.class, c.getId())).isZero();
    }

    @Test
    void billByBill_thePickedOneIsPaid_withNoOldestFirst() throws Exception {
        Customer c = newCustomer(firmA, "Picked");
        List<Long> dues = openingDues(firmA, c.getId(), "112", today.minusDays(50), 7000, "140", today.minusDays(30), 6000);
        long billId = bill(firmA, c.getId(), 2000, 1).path("id").asLong();

        JsonNode p = paid(firmA, c.getId(), 2500, "BILL_BY_BILL", Map.of("openingDueId", dues.get(1)));
        assertThat(openingDue(dues.get(1))).isEqualByComparingTo("3500");
        assertThat(openingDue(dues.get(0))).as("the older one isn't touched").isEqualByComparingTo("7000");
        assertThat(p.path("paidTo").get(0).path("cleared").asBoolean()).isFalse();
        // More than is due on it, a bill and an opening due at once, or one already cleared: refused.
        MvcResult tooMuch = pay(firmA, c.getId(), 4000, "BILL_BY_BILL", Map.of("openingDueId", dues.get(1)));
        assertStatus(tooMuch, 400);
        assertThat(body(tooMuch).path("error").asString())
                .isEqualTo("Rs 4,000 is more than the Rs 3,500 due on opening due " + number(dues.get(1)) + ".");
        assertStatus(pay(firmA, c.getId(), 100, "BILL_BY_BILL", Map.of("openingDueId", dues.get(0), "billId", billId)), 400);
        paid(firmA, c.getId(), 2000, "BILL_BY_BILL", Map.of("billId", billId));
        assertThat(billDue(billId)).isEqualByComparingTo("0");
        assertStatus(pay(firmA, c.getId(), 100, "BILL_BY_BILL", Map.of("billId", billId)), 400);
        assertThat(customerDue(c.getId())).isEqualByComparingTo("10500").isEqualByComparingTo(open(c.getId()));

        // Another customer's opening due, or another firm's: never this customer's to pay.
        Customer other = newCustomer(firmA, "Other");
        List<Long> theirs = openingDues(firmA, other.getId(), "5", null, 900);
        assertStatus(pay(firmA, c.getId(), 100, "BILL_BY_BILL", Map.of("openingDueId", theirs.get(0))), 400);
        List<Long> inB = openingDues(firmB, customerB.getId(), "5", null, 900);
        assertStatus(pay(firmA, c.getId(), 100, "BILL_BY_BILL", Map.of("openingDueId", inB.get(0))), 400);
        assertStatus(pay(firmA, customerB.getId(), 100, "BILL_BY_BILL", Map.of("openingDueId", inB.get(0))), 404);
        assertThat(openingDue(theirs.get(0))).isEqualByComparingTo("900");
        assertThat(openingDue(inB.get(0))).isEqualByComparingTo("900");
    }

    @Test
    void theOpenList_isInLumpSumOrder_withWhatsLeftOnEach() throws Exception {
        Customer c = newCustomer(firmA, "List");
        List<Long> dues = openingDues(firmA, c.getId(), "B", today.minusDays(4), 1500, "A", null, 800);
        String b = number(dues.get(0)), a = number(dues.get(1));
        JsonNode bill = bill(firmA, c.getId(), 1200, 9);
        JsonNode open = body(call(cashier, firmA, GET("/api/v1/customers/" + c.getId() + "/open-dues")));
        assertThat(open).extracting(n -> n.path("kind").asString() + " " + n.path("reference").asString() + " " + n.path("due").decimalValue().intValue())
                .containsExactly("OPENING_DUE " + a + " 800", "BILL " + bill.path("billNumber").asString() + " 1200", "OPENING_DUE " + b + " 1500");
        // A cashier can look, but not take payments on the Customers page.
        assertStatus(call(cashier, firmA, post("/api/v1/customers/" + c.getId() + "/payments"),
                Map.of("amount", 800, "paymentMode", "CASH", "allocation", "BILL_BY_BILL")), 403);
        JsonNode list = body(call(owner, firmA, GET("/api/v1/customers/" + c.getId() + "/opening-dues")));
        assertThat(list).hasSize(2);
        assertThat(list.get(0).path("reference").asString()).isEqualTo(a);
        assertThat(list.get(0).path("writtenRef").asString()).isEqualTo("A");
        assertThat(list.get(0).path("billDate").isNull()).isTrue();
        assertThat(list.get(0).path("addedBy").asString()).isEqualTo(owner.getName());
    }

    @Test
    void aPaymentForAnEarlierDay_isDatedThatDay_onTheOpeningDuesItPays_aLumpSumMayReachANewerOne() throws Exception {
        Customer c = newCustomer(firmA, "Dated dues");
        List<Long> dues = openingDues(firmA, c.getId(), "A", today.minusDays(10), 2000, "B", today.minusDays(2), 3000);
        LocalDate paidOn = today.minusDays(5);
        Instant noon = paidOn.atTime(LocalTime.NOON).atZone(BusinessZone.ZONE).toInstant();
        DateTimeFormatter day = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.ENGLISH);

        JsonNode p = paid(firmA, c.getId(), 2000, "LUMP_SUM", Map.of("paidOn", paidOn.toString()));
        assertThat(Instant.parse(p.path("paidAt").asString())).isEqualTo(noon);
        assertThat(jdbc.queryForObject("SELECT paid_at FROM opening_due_payments WHERE opening_due_id = ?", Timestamp.class,
                dues.get(0)).toInstant()).isEqualTo(noon);
        assertThat(openingDue(dues.get(0))).isEqualByComparingTo("0");

        // B is from three days later. Paying B itself can't be from before it.
        MvcResult picked = pay(firmA, c.getId(), 1000, "BILL_BY_BILL",
                Map.of("openingDueId", dues.get(1), "paidOn", today.minusDays(3).toString()));
        assertStatus(picked, 400);
        assertThat(body(picked).path("error").asString())
                .isEqualTo("The payment date can't be before the bill's date (" + day.format(today.minusDays(2)) + ").");
        assertThat(openingDue(dues.get(1))).isEqualByComparingTo("3000");
        // A lump sum from before reaches it all the same (30 Oct 2026): A is cleared, so it goes on B.
        // The payment keeps its day; its row on B is at noon of B's date, not before B.
        JsonNode lump = paid(firmA, c.getId(), 1000, "LUMP_SUM", Map.of("paidOn", paidOn.toString()));
        assertThat(Instant.parse(lump.path("paidAt").asString())).isEqualTo(noon);
        assertThat(lump.path("paidTo")).extracting(x -> x.path("id").asLong()).containsExactly(dues.get(1));
        assertThat(jdbc.queryForObject("SELECT paid_at FROM opening_due_payments WHERE opening_due_id = ?", Timestamp.class,
                dues.get(1)).toInstant()).isEqualTo(today.minusDays(2).atTime(LocalTime.NOON).atZone(BusinessZone.ZONE).toInstant());
        assertThat(openingDue(dues.get(1))).isEqualByComparingTo("2000");

        paid(firmA, c.getId(), 1000, "BILL_BY_BILL", Map.of("openingDueId", dues.get(1), "paidOn", today.minusDays(2).toString()));
        assertThat(openingDue(dues.get(1))).isEqualByComparingTo("1000");
        assertThat(customerDue(c.getId())).isEqualByComparingTo("1000").isEqualByComparingTo(open(c.getId()));
        // Payment History lists them by the day they were paid, newest first.
        JsonNode history = body(call(owner, firmA, GET("/api/v1/customers/" + c.getId() + "/payments")));
        assertThat(history).extracting(h -> Instant.parse(h.path("paidAt").asString()).atZone(BusinessZone.ZONE).toLocalDate())
                .containsExactly(today.minusDays(2), paidOn, paidOn);
    }
}
