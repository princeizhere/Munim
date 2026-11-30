package com.server.multifirm;

import tools.jackson.databind.JsonNode;
import com.server.model.Customer;
import com.server.model.FirmRole;
import com.server.model.Shop;
import com.server.model.User;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MvcResult;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.*;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * Add Due on the Customers page (owner, 25 Nov 2026): one due a customer owed from before Munim, typed in
 * for that customer, {@code POST /customers/{id}/opening-dues}. It's saved as an opening due (Munim's
 * OD- number by its date, "Typed by hand") and their due goes up by it; Bill History, Record Payment
 * see it as they see Import Dues' ones. Who may: whoever manages customers (Owner,
 * Manager, Accountant), as Import Dues; a Cashier or an Inventory Manager may not. A bill number already
 * added for the customer is refused, naming the one there; with no number every add is a new due.
 * <p>
 * M is a Cashier in firm A and a Manager in firm B.
 */
class OpeningDueAddTest extends VerifyFixtures {

    private final LocalDate today = LocalDate.now(com.server.util.BusinessZone.ZONE);

    private User staff(Shop firm, FirmRole role) {
        User u = user("staff-" + role.name().toLowerCase(Locale.ROOT), role.toRole(), owner);
        member(firm, u, role);
        return u;
    }

    private MvcResult add(User u, Shop firm, long customerId, String ref, LocalDate date, Object amount) throws Exception {
        Map<String, Object> m = new HashMap<>();
        m.put("writtenRef", ref);
        m.put("billDate", date != null ? date.toString() : null);
        m.put("amount", amount);
        return call(u, firm, post("/api/v1/customers/" + customerId + "/opening-dues"), m);
    }

    private int dues(long customerId) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM customer_opening_dues WHERE customer_id = ?", Integer.class, customerId);
    }

    private List<Map<String, Object>> entries(Shop firm, long customerId) {
        return jdbc.queryForList("SELECT * FROM audit_log WHERE shop_id = ? AND action = 'OPENING_DUE_ADDED'"
                + " AND entity_type = 'CUSTOMER' AND entity_id = ? ORDER BY id", firm.getId(), customerId);
    }

    private static String od(LocalDate day) {
        return "OD-" + day.format(DateTimeFormatter.ofPattern("dd-MM-yy")) + "-";
    }

    // ─────────────────────────────────────────────────────────── adding ──

    @Test
    void aDueAdded_isAnOpeningDue_numberedByItsDate_andTheCustomersDueGoesUp_everywhere() throws Exception {
        Customer c = newCustomer(firmA, "Sharma");
        long item = product(firmA, "Atta", 500, 50, null);
        dueBill(firmA, c.getId(), item, 2);                                   // Rs 1,000 on a bill
        assertThat(customerDue(c.getId())).isEqualByComparingTo("1000");

        MvcResult r = add(owner, firmA, c.getId(), " 1187 ", today.minusDays(40), 5000);
        assertStatus(r, 201);
        JsonNode due = body(r);
        assertThat(due.path("reference").asString()).startsWith(od(today.minusDays(40)));
        assertThat(due.path("writtenRef").asString()).isEqualTo("1187");
        assertThat(due.path("billDate").asString()).isEqualTo(today.minusDays(40).toString());
        assertThat(due.path("amount").decimalValue()).isEqualByComparingTo("5000");
        assertThat(due.path("due").decimalValue()).isEqualByComparingTo("5000");
        assertThat(due.path("source").asString()).isEqualTo("TYPED");
        assertThat(customerDue(c.getId())).isEqualByComparingTo("6000");

        // No date: numbered by today, counted as the oldest.
        MvcResult undated = add(owner, firmA, c.getId(), null, null, "250.505");
        assertStatus(undated, 201);
        assertThat(body(undated).path("reference").asString()).startsWith(od(today));
        assertThat(body(undated).path("billDate").isNull()).isTrue();
        assertThat(body(undated).path("amount").decimalValue()).isEqualByComparingTo("250.51");
        assertThat(customerDue(c.getId())).isEqualByComparingTo("6250.51");

        // Bill History lists both (the opening dues list); Record Payment's open dues have them oldest first, the undated one first.
        JsonNode list = body(call(owner, firmA, GET("/api/v1/customers/" + c.getId() + "/opening-dues")));
        assertThat(list).hasSize(2);
        JsonNode open = body(call(owner, firmA, GET("/api/v1/customers/" + c.getId() + "/open-dues")));
        assertThat(open.get(0).path("due").decimalValue()).isEqualByComparingTo("250.51");

        // A lump sum clears it oldest first, as any opening due.
        assertStatus(call(owner, firmA, post("/api/v1/customers/" + c.getId() + "/payments"),
                Map.of("amount", 250.51, "paymentMode", "CASH", "allocation", "LUMP_SUM")), 200);
        assertThat(jdbc.queryForObject("SELECT due_amount FROM customer_opening_dues WHERE customer_id = ? AND bill_date IS NULL",
                BigDecimal.class, c.getId())).isEqualByComparingTo("0");
        assertThat(customerDue(c.getId())).isEqualByComparingTo("6000");
    }

    @Test
    void theSameBillNumberTwice_isRefusedNamingTheOneThere_withNoNumberEachAddIsANewDue() throws Exception {
        Customer c = newCustomer(firmA, "Gupta");
        String number = body(add(owner, firmA, c.getId(), "K-12", today.minusDays(5), 700)).path("reference").asString();

        // The same number (written another way), same date or none: already there, nothing changes.
        for (Object[] again : List.of(new Object[]{"k 12", today.minusDays(5), 700}, new Object[]{"K12", null, 900})) {
            MvcResult r = add(owner, firmA, c.getId(), (String) again[0], (LocalDate) again[1], again[2]);
            assertStatus(r, 400);
            assertThat(body(r).path("error").asString())
                    .isEqualTo("Bill no. " + again[0] + " is already added for " + c.getName() + " as " + number
                            + " (Rs 700). Edit it in Bill History.");
        }
        assertThat(dues(c.getId())).isEqualTo(1);
        assertThat(customerDue(c.getId())).isEqualByComparingTo("700");

        // The same number on another date is another bill (Import Dues' rule); another customer's is theirs.
        assertStatus(add(owner, firmA, c.getId(), "K-12", today.minusDays(9), 700), 201);
        Customer other = newCustomer(firmA, "Verma");
        assertStatus(add(owner, firmA, other.getId(), "K-12", today.minusDays(5), 700), 201);

        // No number: two of the same amount on the same day are two dues.
        assertStatus(add(owner, firmA, c.getId(), "  ", today, 300), 201);
        assertStatus(add(owner, firmA, c.getId(), null, today, 300), 201);
        assertThat(dues(c.getId())).isEqualTo(4);
        assertThat(customerDue(c.getId())).isEqualByComparingTo("2000");
    }

    @Test
    void aWrongAmountOrDate_isRefused_andNothingChanges() throws Exception {
        Customer c = newCustomer(firmA, "Checks");
        assertStatus(add(owner, firmA, c.getId(), null, today, 0), 400);
        assertStatus(add(owner, firmA, c.getId(), null, today, -50), 400);
        assertStatus(add(owner, firmA, c.getId(), null, today, null), 400);
        MvcResult tooBig = add(owner, firmA, c.getId(), null, today, 100_000_001);
        assertStatus(tooBig, 400);
        assertThat(body(tooBig).path("error").asString()).endsWith("is more than Rs 10 crore. Check the amount.");
        MvcResult future = add(owner, firmA, c.getId(), null, today.plusDays(1), 500);
        assertStatus(future, 400);
        assertThat(body(future).path("error").asString()).endsWith("is in the future");
        MvcResult old = add(owner, firmA, c.getId(), null, LocalDate.of(1989, 12, 31), 500);
        assertStatus(old, 400);
        assertThat(body(old).path("error").asString()).endsWith("is too old");
        assertStatus(add(owner, firmA, c.getId(), "x".repeat(61), today, 500), 400);
        assertThat(dues(c.getId())).isZero();
        assertThat(customerDue(c.getId())).isEqualByComparingTo("0");
        assertThat(entries(firmA, c.getId())).isEmpty();
    }

    // ─────────────────────────────────────────────────────────── who may ──

    @Test
    void whoeverManagesCustomers_mayAdd_aCashierOrInventoryManagerGets403_anotherFirmsCustomerIsNotFound() throws Exception {
        Customer c = newCustomer(firmA, "Roles");
        for (FirmRole role : List.of(FirmRole.CASHIER, FirmRole.INVENTORY_MANAGER)) {
            assertStatus(add(staff(firmA, role), firmA, c.getId(), null, today, 100), 403);
        }
        assertStatus(add(mixed, firmA, c.getId(), null, today, 100), 403);       // a Cashier in A
        assertThat(dues(c.getId())).isZero();

        assertStatus(add(staff(firmA, FirmRole.MANAGER), firmA, c.getId(), null, today, 100), 201);
        assertStatus(add(staff(firmA, FirmRole.ACCOUNTANT), firmA, c.getId(), null, today, 200), 201);
        assertStatus(add(owner, firmA, c.getId(), null, today, 300), 201);
        assertThat(customerDue(c.getId())).isEqualByComparingTo("600");

        // M is a Manager in B, and adds there.
        assertStatus(add(mixed, firmB, customerB.getId(), null, today, 400), 201);
        assertThat(customerDue(customerB.getId())).isEqualByComparingTo("400");

        // Firm B's customer from firm A: not found, nothing added.
        assertStatus(add(owner, firmA, customerB.getId(), null, today, 999), 404);
        assertThat(dues(customerB.getId())).isEqualTo(1);
        assertThat(customerDue(customerB.getId())).isEqualByComparingTo("400");
    }

    // ───────────────────────────────────────────────────── log, advance ──

    @Test
    void theLogKeepsWhoAddedItAndWhat_onTheCustomer() throws Exception {
        Customer c = newCustomer(firmA, "Logged");
        User manager = staff(firmA, FirmRole.MANAGER);
        String number = body(add(manager, firmA, c.getId(), "88", today.minusDays(3), 1500)).path("reference").asString();

        List<Map<String, Object>> rows = entries(firmA, c.getId());
        assertThat(rows).hasSize(1);
        assertThat(rows.get(0).get("user_id")).isEqualTo(manager.getId());
        assertThat(rows.get(0).get("details").toString()).startsWith("No. " + number + ", ").endsWith(" · " + c.getName());
        String changes = rows.get(0).get("changes").toString();
        assertThat(changes).contains("Rs 1,500", "Typed by hand", "Customer's total due");

        // The customer's own Changes list shows it.
        JsonNode history = body(call(owner, firmA, GET("/api/v1/customers/" + c.getId() + "/history")));
        assertThat(history.toString()).contains("OPENING_DUE_ADDED");
    }

    @Test
    void aCustomerHoldingAnAdvance_paysTheNewDueFromIt() throws Exception {
        Customer c = newCustomer(firmA, "Advance");
        long item = product(firmA, "Oil", 1000, 10, null);
        long bill = dueBill(firmA, c.getId(), item, 1).path("id").asLong();
        assertStatus(call(owner, firmA, post("/api/v1/customers/" + c.getId() + "/payments"),
                Map.of("amount", 1000, "paymentMode", "CASH", "allocation", "LUMP_SUM")), 200);
        // The bill is cancelled: the Rs 1,000 paid on it is the customer's advance.
        assertStatus(call(owner, firmA, patch("/api/v1/bills/" + bill + "/cancel")), 200);
        assertThat(customerDue(c.getId())).isEqualByComparingTo("-1000");

        JsonNode due = body(add(owner, firmA, c.getId(), null, today, 600));
        assertThat(customerDue(c.getId())).isEqualByComparingTo("-400");
        assertThat(jdbc.queryForObject("SELECT due_amount FROM customer_opening_dues WHERE id = ?", BigDecimal.class,
                due.path("id").asLong())).isEqualByComparingTo("0");
        assertThat(entries(firmA, c.getId()).get(0).get("changes").toString()).contains("From advance");
    }
}
