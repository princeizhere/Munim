package com.server.multifirm;

import tools.jackson.databind.JsonNode;
import com.server.model.Customer;
import com.server.model.FirmRole;
import com.server.model.Shop;
import com.server.model.User;
import com.server.service.ActivityChanges;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MvcResult;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.*;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

/**
 * Correcting an opening due that Import Dues read or someone typed wrong (decided 27 Oct 2026):
 * the Owner and a Manager may edit its date and amount, or delete it; its number is Munim's and
 * stays (28 Oct 2026, OpeningDueNumberTest). Nobody else may (DUES_CORRECT). The amount can't go below what's already paid on it, and one with anything
 * paid on it can't be deleted. The customer's due and the oldest-first order
 * follow the change, and the log keeps who did it, on the customer.
 * <p>
 * M is a Cashier in firm A and a Manager in firm B.
 */
class OpeningDueCorrectionTest extends VerifyFixtures {

    private final LocalDate today = LocalDate.now();

    // ───────────────────────────────────────────────────────────── helpers ──

    private User staff(Shop firm, FirmRole role) {
        User u = user("staff-" + role.name().toLowerCase(Locale.ROOT), role.toRole(), owner);
        member(firm, u, role);
        return u;
    }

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

    private static Map<String, Object> fields(LocalDate date, Object amount) {
        Map<String, Object> m = new HashMap<>();
        m.put("billDate", date != null ? date.toString() : null);
        m.put("amount", amount);
        return m;
    }

    private MvcResult change(User u, Shop firm, long customerId, long dueId, Map<String, Object> body) throws Exception {
        return call(u, firm, put("/api/v1/customers/" + customerId + "/opening-dues/" + dueId), body);
    }

    private MvcResult remove(User u, Shop firm, long customerId, long dueId) throws Exception {
        return call(u, firm, delete("/api/v1/customers/" + customerId + "/opening-dues/" + dueId));
    }

    /** written number | bill date | amount | due of an opening due, or "gone". */
    private String row(long id) {
        List<String> r = jdbc.query("SELECT written_ref, bill_date, amount, due_amount FROM customer_opening_dues WHERE id = ?",
                (rs, i) -> rs.getString(1) + "|" + rs.getString(2) + "|" + rs.getBigDecimal(3).intValue() + "|"
                        + rs.getBigDecimal(4).intValue(), id);
        return r.isEmpty() ? "gone" : r.get(0);
    }

    /** Munim's number for the opening due (OD-…). */
    private String number(long id) {
        return jdbc.queryForObject("SELECT reference FROM customer_opening_dues WHERE id = ?", String.class, id);
    }

    private BigDecimal openingDue(long id) {
        return jdbc.queryForObject("SELECT due_amount FROM customer_opening_dues WHERE id = ?", BigDecimal.class, id);
    }

    /** What the customer still owes on, bill by bill: the balance must always equal this. */
    private BigDecimal open(long customerId) {
        return activeBillsDue(customerId).add(jdbc.queryForObject(
                "SELECT COALESCE(SUM(due_amount), 0) FROM customer_opening_dues WHERE customer_id = ?", BigDecimal.class, customerId));
    }

    private void payOn(Shop firm, long customerId, long dueId, long amount) throws Exception {
        assertStatus(call(owner, firm, post("/api/v1/customers/" + customerId + "/payments"), Map.of(
                "amount", amount, "paymentMode", "CASH", "allocation", "BILL_BY_BILL", "openingDueId", dueId)), 200);
    }

    private List<Map<String, Object>> entries(Shop firm, String action, long customerId) {
        return jdbc.queryForList("SELECT * FROM audit_log WHERE shop_id = ? AND action = ? AND entity_type = 'CUSTOMER'"
                + " AND entity_id = ? ORDER BY id DESC", firm.getId(), action, customerId);
    }

    /** The entry's changes, as field → [from, to]. */
    private Map<String, List<String>> changes(Map<String, Object> row) throws Exception {
        Map<String, List<String>> out = new LinkedHashMap<>();
        Object raw = row.get("changes");
        if (raw == null) return out;
        for (JsonNode c : json.readTree(raw.toString())) {
            out.put(c.path("field").asString(), Arrays.asList(
                    c.path("from").isNull() ? null : c.path("from").asString(),
                    c.path("to").isNull() ? null : c.path("to").asString()));
        }
        return out;
    }

    // ─────────────────────────────────────────────────────────── who may ──

    @Test
    void theOwnerAndAManager_mayEditAndDelete_everyoneElseGets403_andNothingChanges() throws Exception {
        Customer c = newCustomer(firmA, "Sharma");
        List<Long> dues = openingDues(firmA, c.getId(), "112", today.minusDays(20), 6000, "140", today.minusDays(9), 7000,
                "150", null, 900);
        String before112 = row(dues.get(0));

        for (FirmRole role : List.of(FirmRole.ACCOUNTANT, FirmRole.CASHIER, FirmRole.INVENTORY_MANAGER)) {
            User u = staff(firmA, role);
            assertStatus(change(u, firmA, c.getId(), dues.get(0), fields(today.minusDays(20), 5000)), 403);
            assertStatus(remove(u, firmA, c.getId(), dues.get(1)), 403);
        }
        // M is a Cashier in A: the firm's role decides.
        assertStatus(change(mixed, firmA, c.getId(), dues.get(0), fields(today.minusDays(20), 5000)), 403);
        assertStatus(remove(mixed, firmA, c.getId(), dues.get(1)), 403);
        assertThat(row(dues.get(0))).isEqualTo(before112);
        assertThat(row(dues.get(1))).isNotEqualTo("gone");
        assertThat(customerDue(c.getId())).isEqualByComparingTo("13900");
        assertThat(entries(firmA, "OPENING_DUE_EDITED", c.getId())).isEmpty();
        assertThat(entries(firmA, "OPENING_DUE_DELETED", c.getId())).isEmpty();

        // A Manager edits one and deletes another; the Owner too.
        User manager = staff(firmA, FirmRole.MANAGER);
        MvcResult edited = change(manager, firmA, c.getId(), dues.get(0), fields(today.minusDays(20), 5000));
        assertStatus(edited, 200);
        assertThat(body(edited).path("amount").decimalValue()).isEqualByComparingTo("5000");
        assertThat(body(edited).path("due").decimalValue()).isEqualByComparingTo("5000");
        assertStatus(remove(manager, firmA, c.getId(), dues.get(2)), 204);
        String number140 = number(dues.get(1));
        assertStatus(change(owner, firmA, c.getId(), dues.get(1), fields(today.minusDays(8), 7000)), 200);
        assertThat(row(dues.get(1))).isEqualTo("140|" + today.minusDays(8) + "|7000|7000");
        assertThat(number(dues.get(1))).isEqualTo(number140);
        assertStatus(remove(owner, firmA, c.getId(), dues.get(1)), 204);
        assertThat(row(dues.get(1))).isEqualTo("gone");
        assertThat(customerDue(c.getId())).isEqualByComparingTo("5000").isEqualByComparingTo(open(c.getId()));

        // M is a Manager in B.
        List<Long> inB = openingDues(firmB, customerB.getId(), "9", null, 400);
        assertStatus(change(mixed, firmB, customerB.getId(), inB.get(0), fields(null, 450)), 200);
        assertThat(customerDue(customerB.getId())).isEqualByComparingTo("450");
    }

    // ─────────────────────────────────────────────────────────── editing ──

    @Test
    void editingTheAmount_movesTheCustomersDue() throws Exception {
        Customer c = newCustomer(firmA, "Ageing");
        List<Long> dues = openingDues(firmA, c.getId(), "112", today.minusDays(40), 6000, "140", today.minusDays(10), 7000);
        assertThat(customerDue(c.getId())).isEqualByComparingTo("13000");

        // Lower: the due goes down by the difference.
        assertStatus(change(owner, firmA, c.getId(), dues.get(0), fields(today.minusDays(40), 5000)), 200);
        assertThat(customerDue(c.getId())).isEqualByComparingTo("12000").isEqualByComparingTo(open(c.getId()));

        // Raise and take the date off: no date ages as the oldest (60+ days). The number stays.
        String number140 = number(dues.get(1));
        MvcResult r = change(owner, firmA, c.getId(), dues.get(1), fields(null, 7500));
        assertStatus(r, 200);
        assertThat(body(r).path("reference").asString()).isEqualTo(number140).startsWith("OD-" + today.minusDays(10)
                .format(java.time.format.DateTimeFormatter.ofPattern("dd-MM-yy")));
        assertThat(body(r).path("writtenRef").asString()).isEqualTo("140");
        assertThat(body(r).path("billDate").isNull()).isTrue();
        assertThat(customerDue(c.getId())).isEqualByComparingTo("12500").isEqualByComparingTo(open(c.getId()));

        // A date in the future, or an amount of nothing, is refused and changes nothing.
        MvcResult future = change(owner, firmA, c.getId(), dues.get(0), fields(today.plusDays(3), 5000));
        assertStatus(future, 400);
        assertThat(body(future).path("error").asString()).endsWith("is in the future");
        assertStatus(change(owner, firmA, c.getId(), dues.get(0), fields(today.minusDays(40), 0)), 400);
        assertStatus(change(owner, firmA, c.getId(), dues.get(0), fields(today.minusDays(40), null)), 400);
        assertThat(row(dues.get(0))).isEqualTo("112|" + today.minusDays(40) + "|5000|5000");
        assertThat(customerDue(c.getId())).isEqualByComparingTo("12500");
    }

    @Test
    void anAmountBelowWhatsPaid_isRefused_andExactlyThePaidAmountClearsIt() throws Exception {
        Customer c = newCustomer(firmA, "Part paid");
        List<Long> dues = openingDues(firmA, c.getId(), "112", today.minusDays(30), 6000);
        payOn(firmA, c.getId(), dues.get(0), 4000);
        assertThat(customerDue(c.getId())).isEqualByComparingTo("2000");

        MvcResult tooLow = change(owner, firmA, c.getId(), dues.get(0), fields(today.minusDays(30), 3000));
        assertStatus(tooLow, 400);
        assertThat(body(tooLow).path("error").asString()).isEqualTo("Rs 4,000 is already paid on it, so the amount can't be less.");
        assertThat(row(dues.get(0))).isEqualTo("112|" + today.minusDays(30) + "|6000|2000");
        assertThat(customerDue(c.getId())).isEqualByComparingTo("2000");

        // Down to exactly what's paid: cleared, and the customer owes nothing more on it.
        assertStatus(change(owner, firmA, c.getId(), dues.get(0), fields(today.minusDays(30), 4000)), 200);
        assertThat(openingDue(dues.get(0))).isEqualByComparingTo("0");
        assertThat(customerDue(c.getId())).isEqualByComparingTo("0").isEqualByComparingTo(open(c.getId()));
        JsonNode history = body(call(owner, firmA, GET("/api/v1/customers/" + c.getId() + "/payments"))).get(0);
        assertThat(history.path("paidTo").get(0).path("cleared").asBoolean()).isTrue();

        // Back up: open again, with the payment still counted.
        assertStatus(change(owner, firmA, c.getId(), dues.get(0), fields(today.minusDays(30), 4500)), 200);
        assertThat(openingDue(dues.get(0))).isEqualByComparingTo("500");
        assertThat(customerDue(c.getId())).isEqualByComparingTo("500").isEqualByComparingTo(open(c.getId()));
    }

    @Test
    void afterAnEdit_aLumpSumStillClearsOldestFirst_byTheNewDate() throws Exception {
        Customer c = newCustomer(firmA, "Order");
        List<Long> dues = openingDues(firmA, c.getId(), "A", today.minusDays(30), 2000, "B", today.minusDays(10), 3000);
        String a = number(dues.get(0)), b = number(dues.get(1));
        JsonNode bill = dueBill(firmA, c.getId(), product(firmA, "Item", 1000, 10, null), 1);
        jdbc.update("UPDATE bills SET created_at = now() - make_interval(days => 20) WHERE id = ?", bill.path("id").asLong());

        // B was the newest; dated 50 days ago it's now the oldest.
        assertStatus(change(owner, firmA, c.getId(), dues.get(1), fields(today.minusDays(50), 3000)), 200);
        JsonNode openList = body(call(owner, firmA, GET("/api/v1/customers/" + c.getId() + "/open-dues")));
        assertThat(openList).extracting(n -> n.path("kind").asString() + " " + n.path("reference").asString())
                .containsExactly("OPENING_DUE " + b, "OPENING_DUE " + a, "BILL " + bill.path("billNumber").asString());

        JsonNode p = body(call(owner, firmA, post("/api/v1/customers/" + c.getId() + "/payments"),
                Map.of("amount", 4000, "paymentMode", "CASH", "allocation", "LUMP_SUM")));
        assertThat(p.path("paidTo")).extracting(n -> n.path("reference").asString() + " " + n.path("amount").decimalValue().intValue())
                .containsExactly(b + " 3000", a + " 1000");
        assertThat(openingDue(dues.get(1))).isEqualByComparingTo("0");
        assertThat(openingDue(dues.get(0))).isEqualByComparingTo("1000");
        assertThat(activeBillsDue(c.getId())).isEqualByComparingTo("1000");

        // A with no date is older than any dated one: the next lump sum takes it before the bill.
        assertStatus(change(owner, firmA, c.getId(), dues.get(0), fields(null, 2000)), 200);
        JsonNode next = body(call(owner, firmA, post("/api/v1/customers/" + c.getId() + "/payments"),
                Map.of("amount", 1000, "paymentMode", "CASH", "allocation", "LUMP_SUM")));
        assertThat(next.path("paidTo")).extracting(n -> n.path("reference").asString()).containsExactly(a);
        assertThat(openingDue(dues.get(0))).isEqualByComparingTo("0");
        assertThat(customerDue(c.getId())).isEqualByComparingTo("1000").isEqualByComparingTo(open(c.getId()));
    }

    // ────────────────────────────────────────────────────────── deleting ──

    @Test
    void deletingAnUnpaidOne_lowersTheDue_andAPartPaidOneIsRefused() throws Exception {
        Customer c = newCustomer(firmA, "Delete");
        List<Long> dues = openingDues(firmA, c.getId(), "A", today.minusDays(12), 3000, "B", today.minusDays(5), 5000);
        payOn(firmA, c.getId(), dues.get(1), 1000);
        assertThat(customerDue(c.getId())).isEqualByComparingTo("7000");

        assertStatus(remove(owner, firmA, c.getId(), dues.get(0)), 204);
        assertThat(row(dues.get(0))).isEqualTo("gone");
        assertThat(customerDue(c.getId())).isEqualByComparingTo("4000").isEqualByComparingTo(open(c.getId()));

        MvcResult refused = remove(owner, firmA, c.getId(), dues.get(1));
        assertStatus(refused, 400);
        assertThat(body(refused).path("error").asString())
                .isEqualTo("Rs 1,000 is already paid on it, so it can't be deleted. Edit the amount instead.");
        assertThat(row(dues.get(1))).isEqualTo("B|" + today.minusDays(5) + "|5000|4000");
        assertThat(customerDue(c.getId())).isEqualByComparingTo("4000");
        assertThat(entries(firmA, "OPENING_DUE_DELETED", c.getId())).hasSize(1);
        // Gone means gone: a second delete finds nothing.
        assertStatus(remove(owner, firmA, c.getId(), dues.get(0)), 404);
    }

    @Test
    void anotherFirmsOpeningDue_orAnotherCustomers_isNotFound() throws Exception {
        List<Long> inB = openingDues(firmB, customerB.getId(), "9", null, 900);
        Customer other = newCustomer(firmA, "Other");
        List<Long> theirs = openingDues(firmA, other.getId(), "5", null, 300);
        String beforeB = row(inB.get(0));

        assertStatus(change(owner, firmA, customerB.getId(), inB.get(0), fields(null, 100)), 404);
        assertStatus(change(owner, firmA, customerA.getId(), inB.get(0), fields(null, 100)), 404);
        assertStatus(remove(owner, firmA, customerB.getId(), inB.get(0)), 404);
        assertStatus(remove(owner, firmA, customerA.getId(), inB.get(0)), 404);
        // Another owner's firm: the same.
        assertStatus(change(otherOwner, firmC, customerB.getId(), inB.get(0), fields(null, 100)), 404);
        // Another customer's, in the same firm.
        assertStatus(change(owner, firmA, customerA.getId(), theirs.get(0), fields(null, 100)), 404);
        assertStatus(remove(owner, firmA, customerA.getId(), theirs.get(0)), 404);

        assertThat(row(inB.get(0))).isEqualTo(beforeB);
        assertThat(row(theirs.get(0))).isEqualTo("5|null|300|300");
        assertThat(customerDue(customerB.getId())).isEqualByComparingTo("900");
        assertThat(customerDue(customerA.getId())).isEqualByComparingTo("0");
    }

    // ─────────────────────────────────────────────────────────────── log ──

    @Test
    void theLog_keepsWhoChangedWhat_andTheCustomersChangesListShowsIt() throws Exception {
        Customer c = newCustomer(firmA, "Logged");
        List<Long> dues = openingDues(firmA, c.getId(), "112", today.minusDays(20), 6000, "140", null, 700);
        User manager = staff(firmA, FirmRole.MANAGER);

        String number112 = number(dues.get(0)), number140 = number(dues.get(1));
        // An edit: before → after for each changed field, and the customer's total due.
        assertStatus(change(manager, firmA, c.getId(), dues.get(0), fields(today.minusDays(21), 5500)), 200);
        List<Map<String, Object>> edits = entries(firmA, "OPENING_DUE_EDITED", c.getId());
        assertThat(edits).hasSize(1);
        Map<String, Object> e = edits.get(0);
        assertThat(e.get("user_id")).isEqualTo(manager.getId());
        assertThat(e.get("actor_role")).isEqualTo("MANAGER");
        assertThat(e.get("area")).isEqualTo("CUSTOMERS");
        assertThat((String) e.get("details")).isEqualTo("No. " + number112 + ", " + ActivityChanges.day(today.minusDays(21)) + " · " + c.getName());
        assertThat(changes(e)).containsExactly(
                Map.entry("Date", Arrays.asList(ActivityChanges.day(today.minusDays(20)), ActivityChanges.day(today.minusDays(21)))),
                Map.entry("Amount", Arrays.asList("Rs 6,000", "Rs 5,500")),
                Map.entry("Still due", Arrays.asList("Rs 6,000", "Rs 5,500")),
                Map.entry("Customer's total due", Arrays.asList("Rs 6,700", "Rs 6,200")));

        // Saving with nothing changed adds nothing.
        assertStatus(change(manager, firmA, c.getId(), dues.get(0), fields(today.minusDays(21), 5500)), 200);
        assertThat(entries(firmA, "OPENING_DUE_EDITED", c.getId())).hasSize(1);

        // A delete keeps a full copy of what was deleted.
        assertStatus(remove(owner, firmA, c.getId(), dues.get(1)), 204);
        Map<String, Object> d = entries(firmA, "OPENING_DUE_DELETED", c.getId()).get(0);
        assertThat(d.get("user_id")).isEqualTo(owner.getId());
        assertThat((String) d.get("details")).isEqualTo("No. " + number140 + ", no date · " + c.getName());
        Map<String, List<String>> was = changes(d);
        assertThat(was).containsEntry("Bill no.", Arrays.asList(number140, null))
                .containsEntry("Written as", Arrays.asList("140", null))
                .containsEntry("Date", Arrays.asList("No date", null))
                .containsEntry("Amount", Arrays.asList("Rs 700", null))
                .containsEntry("Paid", Arrays.asList("Rs 0", null))
                .containsEntry("Still due", Arrays.asList("Rs 700", null))
                .containsEntry("Added from", Arrays.asList("A photo", null))
                .containsEntry("Added by", Arrays.asList(owner.getName(), null))
                .containsEntry("Customer's total due", Arrays.asList("Rs 6,200", "Rs 5,500"));
        assertThat(was.get("Added on").get(0)).isNotBlank();

        // The customer shows both, with who did them; the owner changed it last.
        JsonNode h = body(call(cashier, firmA, GET("/api/v1/customers/" + c.getId() + "/history")));
        List<String> steps = new ArrayList<>();
        for (JsonNode x : h.path("history")) steps.add(x.path("actorName").asString() + " " + x.path("label").asString());
        assertThat(steps).containsExactly(manager.getName() + " edited an opening due", owner.getName() + " deleted an opening due");
        assertThat(h.path("changedByName").asString()).isEqualTo(owner.getName());

        // A refused change leaves no entry.
        payOn(firmA, c.getId(), dues.get(0), 100);
        assertStatus(remove(owner, firmA, c.getId(), dues.get(0)), 400);
        assertStatus(change(owner, firmA, c.getId(), dues.get(0), fields(today.minusDays(21), 50)), 400);
        assertThat(entries(firmA, "OPENING_DUE_DELETED", c.getId())).hasSize(1);
        assertThat(entries(firmA, "OPENING_DUE_EDITED", c.getId())).hasSize(1);
    }
}
