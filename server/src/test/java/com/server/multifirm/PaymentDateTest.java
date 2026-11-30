package com.server.multifirm;

import tools.jackson.databind.JsonNode;
import com.server.model.Customer;
import com.server.util.BusinessZone;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MvcResult;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * The payment date on Record Payment (29 Oct 2026): today unless an earlier day is picked
 * ({@code paidOn}, yyyy-MM-dd) on a customer's payment (lump sum or bill by bill), a bill's
 * payment and a supplier's payment. An earlier day is stored at noon India time (a minute after a
 * bill it pays made later that day), on the payment and on every bill row it writes, so Payment
 * History and the bill show it on that day. A future day and one before 2000 are
 * refused; no day is today, as before. Paying one bill (bill by bill, or on the bill) can't be dated
 * before it. A lump sum never is refused for its date (30 Oct 2026, the owner: "it would first clear
 * the old dues; if some amount is left, then clear it from newer dues"): it keeps its day, and its
 * row on a bill made after that day is stored a minute after the bill (an opening due dated after
 * it: noon of its date), never in the future.
 */
class PaymentDateTest extends VerifyFixtures {

    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.ENGLISH);

    private final LocalDate today = LocalDate.now(BusinessZone.ZONE);
    private final LocalDate threeDaysAgo = today.minusDays(3);

    /** A Rs {@code price} bill on credit, made {@code daysAgo} days ago (at this time of day). */
    private long bill(long customerId, long price, int daysAgo) throws Exception {
        long id = dueBill(firmA, customerId, product(firmA, "Dated", price, 10, null), 1).path("id").asLong();
        jdbc.update("UPDATE bills SET created_at = now() - make_interval(days => ?) WHERE id = ?", daysAgo, id);
        return id;
    }

    private MvcResult pay(String url, long amount, LocalDate paidOn, Map<String, Object> extra) throws Exception {
        Map<String, Object> req = new HashMap<>(extra);
        req.put("amount", amount);
        req.put("paymentMode", "CASH");
        if (paidOn != null) req.put("paidOn", paidOn.toString());
        return call(owner, firmA, post(url), req);
    }

    private static ZonedDateTime india(String instant) {
        return Instant.parse(instant).atZone(BusinessZone.ZONE);
    }

    private static Instant noonOf(LocalDate day) {
        return day.atTime(LocalTime.NOON).atZone(BusinessZone.ZONE).toInstant();
    }

    private Instant paidAt(String table, String where, Object... args) {
        return jdbc.queryForObject("SELECT paid_at FROM " + table + " WHERE " + where, Timestamp.class, args).toInstant();
    }

    private String lastActivity(String action) {
        return jdbc.queryForObject("SELECT details FROM audit_log WHERE shop_id = ? AND action = ? ORDER BY id DESC LIMIT 1",
                String.class, firmA.getId(), action);
    }

    @Test
    void aLumpSumForAnEarlierDay_isStoredAndShownOnThatDay_onItsBillRowsToo() throws Exception {
        Customer c = newCustomer(firmA, "Lump dated");
        long older = bill(c.getId(), 2000, 10);
        long newer = bill(c.getId(), 3000, 6);

        MvcResult r = pay("/api/v1/customers/" + c.getId() + "/payments", 2500, threeDaysAgo, Map.of("allocation", "LUMP_SUM"));
        assertStatus(r, 200);
        JsonNode p = body(r);
        // Noon India time on that day, the same on the payment and the bill rows it wrote.
        assertThat(Instant.parse(p.path("paidAt").asString())).isEqualTo(noonOf(threeDaysAgo));
        assertThat(paidAt("payments", "bill_id = ?", older)).isEqualTo(noonOf(threeDaysAgo));
        assertThat(paidAt("payments", "bill_id = ?", newer)).isEqualTo(noonOf(threeDaysAgo));
        assertThat(customerDue(c.getId())).isEqualByComparingTo("2500");

        // Payment History and the customer's last payment show it on that day.
        JsonNode history = body(call(owner, firmA, GET("/api/v1/customers/" + c.getId() + "/payments")));
        assertThat(india(history.get(0).path("paidAt").asString()).toLocalDate()).isEqualTo(threeDaysAgo);
        JsonNode customer = body(call(owner, firmA, GET("/api/v1/customers/" + c.getId())));
        assertThat(india(customer.path("lastPaymentDate").asString()).toLocalDate()).isEqualTo(threeDaysAgo);
        // The activity log says which day it was paid.
        assertThat(lastActivity("CUSTOMER_PAYMENT"))
                .isEqualTo("Rs 2,500 Cash · paid on " + DAY.format(threeDaysAgo) + " · " + c.getName());
    }

    @Test
    void billByBill_forAnEarlierDay_isDatedThatDay_butNeverBeforeTheBill() throws Exception {
        Customer c = newCustomer(firmA, "Bill dated");
        long old = bill(c.getId(), 4000, 8);
        long recent = bill(c.getId(), 1500, 1);

        JsonNode p = body(pay("/api/v1/customers/" + c.getId() + "/payments", 1000, threeDaysAgo,
                Map.of("allocation", "BILL_BY_BILL", "billId", old)));
        assertThat(Instant.parse(p.path("paidAt").asString())).isEqualTo(noonOf(threeDaysAgo));
        assertThat(paidAt("payments", "bill_id = ?", old)).isEqualTo(noonOf(threeDaysAgo));
        assertThat(lastActivity("CUSTOMER_PAYMENT"))
                .isEqualTo("Rs 1,000 Cash · bill by bill · paid on " + DAY.format(threeDaysAgo) + " · " + c.getName());

        // The bill made yesterday can't have been paid three days ago: picked, or matched by amount.
        LocalDate recentDay = today.minusDays(1);
        for (Map<String, Object> how : List.<Map<String, Object>>of(
                Map.of("allocation", "BILL_BY_BILL", "billId", recent), Map.of("allocation", "BILL_BY_BILL"))) {
            MvcResult r = pay("/api/v1/customers/" + c.getId() + "/payments", 1500, threeDaysAgo, how);
            assertStatus(r, 400);
            assertThat(body(r).path("error").asString())
                    .isEqualTo("The payment date can't be before the bill's date (" + DAY.format(recentDay) + ").");
        }
        assertThat(customerDue(c.getId())).isEqualByComparingTo("4500");
        // A lump sum for that day isn't refused: it clears the old bill first (below).
        assertStatus(pay("/api/v1/customers/" + c.getId() + "/payments", 3000, threeDaysAgo, Map.of()), 200);
        assertThat(customerDue(c.getId())).isEqualByComparingTo("1500").isEqualByComparingTo(activeBillsDue(c.getId()));
    }

    /** Saves opening dues for the customer (as Import Dues does): written number, date (null: none), amount. Their ids, in order. */
    private List<Long> openingDues(long customerId, Object... refDateAmount) throws Exception {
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
        assertStatus(call(owner, firmA, post("/api/v1/customers/opening-dues"), Map.of("lines", lines)), 201);
        List<Long> ids = new ArrayList<>();
        for (int i = 0; i < refDateAmount.length; i += 3) {
            ids.add(jdbc.queryForObject("SELECT id FROM customer_opening_dues WHERE customer_id = ? AND written_ref = ?",
                    Long.class, customerId, refDateAmount[i]));
        }
        return ids;
    }

    private Instant billMade(long billId) {
        return jdbc.queryForObject("SELECT created_at FROM bills WHERE id = ?", Timestamp.class, billId).toInstant();
    }

    @Test
    void aLumpSumForAnEarlierDay_isNeverRefused_clearsTheOldestFirst_thenGoesOnNewerOnes() throws Exception {
        // The owner (30 Oct 2026): "If we record the lump sum payment it would first clear the old dues.
        // If some amount is left, then clear it from newer dues."
        Customer c = newCustomer(firmA, "Lump reaches newer");
        List<Long> dues = openingDues(c.getId(), "U-" + run, null, 500, "N-" + run, today.minusDays(2), 700);
        long undated = dues.get(0), newerDue = dues.get(1);
        long old = bill(c.getId(), 1000, 8);
        long recent = bill(c.getId(), 1500, 1);
        assertThat(customerDue(c.getId())).isEqualByComparingTo("3700");

        // Dated three days ago, it reaches the opening due of two days ago and yesterday's bill too.
        MvcResult r = pay("/api/v1/customers/" + c.getId() + "/payments", 3200, threeDaysAgo, Map.of("allocation", "LUMP_SUM"));
        assertStatus(r, 200);
        JsonNode p = body(r);
        // Oldest first: the undated opening due, the old bill, the newer opening due, then Rs 1,000 of yesterday's bill.
        assertThat(p.path("paidTo")).extracting(x -> x.path("kind").asString() + " " + x.path("id").asLong() + " "
                + x.path("amount").decimalValue().intValue() + " " + x.path("cleared").asBoolean())
                .containsExactly("OPENING_DUE " + undated + " 500 true", "BILL " + old + " 1000 true",
                        "OPENING_DUE " + newerDue + " 700 true", "BILL " + recent + " 1000 false");
        assertThat(customerDue(c.getId())).isEqualByComparingTo("500");
        assertThat(jdbc.queryForObject("SELECT due_amount FROM bills WHERE id = ?", BigDecimal.class, recent)).isEqualByComparingTo("500");
        assertThat(customerDue(c.getId())).isEqualByComparingTo(activeBillsDue(c.getId()).add(jdbc.queryForObject(
                "SELECT COALESCE(SUM(due_amount), 0) FROM customer_opening_dues WHERE customer_id = ?", BigDecimal.class, c.getId())));

        // The payment keeps the day picked: noon India time, three days ago.
        Instant noon = noonOf(threeDaysAgo);
        assertThat(Instant.parse(p.path("paidAt").asString())).isEqualTo(noon);
        assertThat(paidAt("customer_payments", "id = ?", p.path("id").asLong())).isEqualTo(noon);
        // Its rows: on the older ones that day; on the newer opening due noon of its date; on
        // yesterday's bill a minute after the bill was made, so the bill never shows it before it existed.
        assertThat(paidAt("opening_due_payments", "opening_due_id = ?", undated)).isEqualTo(noon);
        assertThat(paidAt("payments", "bill_id = ?", old)).isEqualTo(noon);
        assertThat(paidAt("opening_due_payments", "opening_due_id = ?", newerDue)).isEqualTo(noonOf(today.minusDays(2)));
        assertThat(paidAt("payments", "bill_id = ?", recent)).isEqualTo(billMade(recent).plusSeconds(60));
        JsonNode onBill = body(call(owner, firmA, GET("/api/v1/bills/" + recent))).path("payments");
        assertThat(onBill).hasSize(1);
        assertThat(Instant.parse(onBill.get(0).path("paidAt").asString())).isAfter(billMade(recent));

        // Payment History and the customer's last payment: three days ago.
        JsonNode history = body(call(owner, firmA, GET("/api/v1/customers/" + c.getId() + "/payments")));
        assertThat(history).hasSize(1);
        assertThat(india(history.get(0).path("paidAt").asString()).toLocalDate()).isEqualTo(threeDaysAgo);
        JsonNode customer = body(call(owner, firmA, GET("/api/v1/customers/" + c.getId())));
        assertThat(india(customer.path("lastPaymentDate").asString()).toLocalDate()).isEqualTo(threeDaysAgo);
        assertThat(lastActivity("CUSTOMER_PAYMENT")).startsWith("Rs 3,200 Cash · paid on " + DAY.format(threeDaysAgo) + " · ");
    }

    @Test
    void aLumpSumReachingABillMadeAMomentAgo_isStoredAfterTheBill_neverInTheFuture() throws Exception {
        Customer c = newCustomer(firmA, "Lump just now");
        long old = bill(c.getId(), 600, 9);
        long justNow = dueBill(firmA, c.getId(), product(firmA, "Fresh", 400, 10, null), 1).path("id").asLong();

        JsonNode p = body(pay("/api/v1/customers/" + c.getId() + "/payments", 1000, threeDaysAgo, Map.of()));
        Instant saved = Instant.now();
        assertThat(Instant.parse(p.path("paidAt").asString())).isEqualTo(noonOf(threeDaysAgo));
        assertThat(paidAt("payments", "bill_id = ?", old)).isEqualTo(noonOf(threeDaysAgo));
        Instant row = paidAt("payments", "bill_id = ?", justNow);
        assertThat(row).isAfterOrEqualTo(billMade(justNow)).isBeforeOrEqualTo(saved);
        assertThat(customerDue(c.getId())).isEqualByComparingTo("0");
    }

    @Test
    void billByBill_onANewerBill_isStillRefused_forAnEarlierDay() throws Exception {
        // Only lump sums changed: paying one bill (picked, or matched by amount) can't be from before it.
        Customer c = newCustomer(firmA, "Bill by bill only");
        bill(c.getId(), 700, 9);
        long recent = bill(c.getId(), 1100, 1);
        for (Map<String, Object> how : List.<Map<String, Object>>of(
                Map.of("allocation", "BILL_BY_BILL", "billId", recent), Map.of("allocation", "BILL_BY_BILL"))) {
            MvcResult r = pay("/api/v1/customers/" + c.getId() + "/payments", 1100, threeDaysAgo, how);
            assertStatus(r, 400);
            assertThat(body(r).path("error").asString())
                    .isEqualTo("The payment date can't be before the bill's date (" + DAY.format(today.minusDays(1)) + ").");
        }
        MvcResult onBill = pay("/api/v1/bills/" + recent + "/payments", 100, threeDaysAgo, Map.of());
        assertStatus(onBill, 400);
        assertThat(body(onBill).path("error").asString())
                .isEqualTo("The payment date can't be before the bill's date (" + DAY.format(today.minusDays(1)) + ").");
        assertThat(customerDue(c.getId())).isEqualByComparingTo("1800");
    }

    @Test
    void aBillPayment_forAnEarlierDay_isDatedThatDay_listedInDateOrder() throws Exception {
        Customer c = newCustomer(firmA, "Bill payment dated");
        long billId = bill(c.getId(), 5000, 5);
        String url = "/api/v1/bills/" + billId + "/payments";

        assertStatus(pay(url, 1000, null, Map.of()), 201);                  // today
        MvcResult r = pay(url, 2000, threeDaysAgo, Map.of());                  // entered later, for an earlier day
        assertStatus(r, 201);
        // The answer is the bill as it now stands (its panel shows it as is), the new payment first.
        assertThat(Instant.parse(body(r).path("payments").get(0).path("paidAt").asString())).isEqualTo(noonOf(threeDaysAgo));
        assertThat(body(r).path("payments").get(0).path("amount").decimalValue()).isEqualByComparingTo("2000");
        assertThat(customerDue(c.getId())).isEqualByComparingTo("2000");

        // The bill lists its payments in the order they were paid.
        JsonNode payments = body(call(owner, firmA, GET("/api/v1/bills/" + billId))).path("payments");
        assertThat(payments).extracting(n -> n.path("amount").decimalValue().intValue()).containsExactly(2000, 1000);
        assertThat(india(payments.get(0).path("paidAt").asString()).toLocalDate()).isEqualTo(threeDaysAgo);
        assertThat(lastActivity("BILL_PAYMENT")).startsWith("Rs 2,000 Cash · paid on " + DAY.format(threeDaysAgo) + " · ");

        // Not before the bill's day.
        MvcResult before = pay(url, 100, today.minusDays(6), Map.of());
        assertStatus(before, 400);
        assertThat(body(before).path("error").asString())
                .isEqualTo("The payment date can't be before the bill's date (" + DAY.format(today.minusDays(5)) + ").");
    }

    @Test
    void aBillPayment_onTheBillsDay_afterNoon_isStoredAfterTheBill_notAsPaidAtBilling() throws Exception {
        Customer c = newCustomer(firmA, "Same day");
        long billId = bill(c.getId(), 800, 0);
        LocalDate day = today.minusDays(2);
        Instant made = day.atTime(15, 0).atZone(BusinessZone.ZONE).toInstant();
        jdbc.update("UPDATE bills SET created_at = ? WHERE id = ?", Timestamp.from(made), billId);

        assertStatus(pay("/api/v1/bills/" + billId + "/payments", 300, day, Map.of()), 201);
        assertThat(paidAt("payments", "bill_id = ?", billId)).isEqualTo(made.plusSeconds(60));
    }

    @Test
    void aSupplierPayment_forAnEarlierDay_isStoredAndShownOnThatDay() throws Exception {
        long supplier = supplier(firmA, "Dated supplier");
        duePurchase(firmA, supplier, product(firmA, "Bought", 100, 0, null), 10, 100);
        String url = "/api/v1/suppliers/" + supplier + "/payments";

        assertStatus(pay(url, 400, threeDaysAgo, Map.of()), 200);
        assertThat(paidAt("supplier_payments", "supplier_id = ?", supplier)).isEqualTo(noonOf(threeDaysAgo));
        assertThat(supplierDue(supplier)).isEqualByComparingTo("600");
        JsonNode history = body(call(owner, firmA, GET(url)));
        assertThat(india(history.get(0).path("paidAt").asString()).toLocalDate()).isEqualTo(threeDaysAgo);
        String name = jdbc.queryForObject("SELECT name FROM suppliers WHERE id = ?", String.class, supplier);
        assertThat(lastActivity("SUPPLIER_PAYMENT")).isEqualTo("Rs 400 Cash · paid on " + DAY.format(threeDaysAgo) + " · " + name);
    }

    @Test
    void aFutureDay_orOneBefore2000_isRefused_andNothingIsRecorded() throws Exception {
        Customer c = newCustomer(firmA, "Future");
        long billId = bill(c.getId(), 1000, 1);
        long supplier = supplier(firmA, "Future supplier");
        duePurchase(firmA, supplier, product(firmA, "Future item", 100, 0, null), 5, 100);
        LocalDate tomorrow = today.plusDays(1);

        for (String url : List.of("/api/v1/customers/" + c.getId() + "/payments", "/api/v1/bills/" + billId + "/payments",
                "/api/v1/suppliers/" + supplier + "/payments")) {
            MvcResult future = pay(url, 100, tomorrow, Map.of());
            assertStatus(future, 400);
            assertThat(body(future).path("error").asString()).isEqualTo("The payment date can't be in the future.");
        }
        for (String url : List.of("/api/v1/customers/" + c.getId() + "/payments", "/api/v1/suppliers/" + supplier + "/payments")) {
            MvcResult old = pay(url, 100, LocalDate.of(1999, 12, 31), Map.of());
            assertStatus(old, 400);
            assertThat(body(old).path("error").asString()).isEqualTo("The payment date can't be before 1 Jan 2000.");
        }
        assertThat(customerDue(c.getId())).isEqualByComparingTo("1000");
        assertThat(supplierDue(supplier)).isEqualByComparingTo("500");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM payments WHERE bill_id = ?", Integer.class, billId)).isZero();
    }

    @Test
    void noDay_orToday_isNow_asBefore_andARetryKeepsThePaymentSaved() throws Exception {
        Customer c = newCustomer(firmA, "Today");
        bill(c.getId(), 3000, 5);
        String url = "/api/v1/customers/" + c.getId() + "/payments";

        JsonNode none = body(pay(url, 500, null, Map.of()));
        JsonNode todays = body(pay(url, 500, today, Map.of()));
        for (JsonNode p : List.of(none, todays)) {
            assertThat(Duration.between(Instant.parse(p.path("paidAt").asString()), Instant.now()).abs()).isLessThan(Duration.ofMinutes(1));
        }
        assertThat(lastActivity("CUSTOMER_PAYMENT")).isEqualTo("Rs 500 Cash · " + c.getName());

        // The same save sent again records nothing new, whatever day it was for.
        Map<String, Object> retry = Map.of("clientRequestId", "dated-" + run);
        JsonNode first = body(pay(url, 700, threeDaysAgo, retry));
        JsonNode again = body(pay(url, 700, threeDaysAgo, retry));
        assertThat(again.path("id").asLong()).isEqualTo(first.path("id").asLong());
        assertThat(again.path("paidAt").asString()).isEqualTo(first.path("paidAt").asString());
        assertThat(customerDue(c.getId())).isEqualByComparingTo(BigDecimal.valueOf(3000 - 500 - 500 - 700));
    }
}
