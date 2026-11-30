package com.server.multifirm;

import tools.jackson.databind.JsonNode;
import com.server.model.Customer;
import com.server.model.FirmRole;
import com.server.model.Shop;
import com.server.model.User;
import com.server.security.Permission;
import com.server.security.UserPrincipal;
import com.server.util.BusinessZone;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.web.servlet.MvcResult;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.util.*;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

/**
 * A customer's Bill History on the Customers page (29 Oct 2026): their bills counted (cancelled
 * ones too, also apart), their total (cancelled ones left out) and what's still due on their
 * opening dues, which are never listed as bills; the same per month of the shop's calendar,
 * newest first; and a month's bills, newest first, with who made each. Only the customer's own
 * bills in the selected firm; a deleted bill is gone. Another firm's customer is not found, and
 * the bills need BILLS_VIEW as well as CUSTOMERS_VIEW.
 * <p>
 * Firm A: owner O, cashier S. Firm B is O's too; firm C is another owner's.
 */
class CustomerBillHistoryTest extends VerifyFixtures {

    private static int status(MvcResult r) {
        return r.getResponse().getStatus();
    }

    private static Instant at(int month, int day, int hour, int minute) {
        return ZonedDateTime.of(2026, month, day, hour, minute, 0, 0, BusinessZone.ZONE).toInstant();
    }

    /** A bill made by {@code who}: {@code qty} x the product, {@code paid} of it paid in cash, dated {@code when}. */
    private long bill(User who, Shop firm, long customerId, long product, int qty, long paid, Instant when) throws Exception {
        Map<String, Object> req = new HashMap<>();
        req.put("customerId", customerId);
        req.put("items", List.of(Map.of("productId", product, "quantity", qty)));
        req.put("paidAmount", paid);
        if (paid > 0) req.put("paymentMode", "CASH");
        MvcResult r = call(who, firm, post("/api/v1/bills"), req);
        assertStatus(r, 201);
        long id = body(r).path("id").asLong();
        jdbc.update("UPDATE bills SET created_at = ? WHERE id = ?", Timestamp.from(when), id);
        return id;
    }

    private static List<Long> ids(JsonNode list) {
        List<Long> out = new ArrayList<>();
        for (JsonNode b : list) out.add(b.path("id").asLong());
        return out;
    }

    private static BigDecimal money(JsonNode n) {
        return n.decimalValue().stripTrailingZeros();
    }

    private static BigDecimal money(long v) {
        return BigDecimal.valueOf(v).stripTrailingZeros();
    }

    private String history(long customerId) {
        return "/api/v1/customers/" + customerId + "/bills";
    }

    @Test
    void billHistory_countsAndListsTheCustomersOwnBills_newestFirst_byMonth() throws Exception {
        Customer ram = newCustomer(firmA, "Ram Traders");
        Customer other = newCustomer(firmA, "Shyam Stores");
        long product = product(firmA, "Atta", 100, 1000, null);

        // September: Rs 500, paid in full by the owner.
        long sept = bill(owner, firmA, ram.getId(), product, 5, 500, at(9, 15, 10, 0));
        // 1 Oct at 00:30 here (30 Sep in UTC): Rs 300 by the cashier, Rs 100 paid. October in the shop's calendar.
        long octPart = bill(cashier, firmA, ram.getId(), product, 3, 100, at(10, 1, 0, 30));
        // 20 Oct: Rs 400, nothing paid, then cancelled.
        long octCancelled = bill(owner, firmA, ram.getId(), product, 4, 0, at(10, 20, 15, 0));
        assertStatus(call(owner, firmA, patch("/api/v1/bills/" + octCancelled + "/cancel")), 200);
        // A bill deleted since, another customer's bill, and an opening due (a paper bill): none of them listed.
        long deleted = bill(owner, firmA, ram.getId(), product, 2, 0, at(10, 10, 12, 0));
        assertStatus(call(owner, firmA, delete("/api/v1/bills/" + deleted), Map.of("reason", "Made twice")), 204);
        bill(owner, firmA, other.getId(), product, 9, 0, at(10, 12, 12, 0));
        assertStatus(call(owner, firmA, post("/api/v1/customers/opening-dues"), Map.of("lines", List.of(
                Map.of("customerId", ram.getId(), "amount", 700, "source", "TYPED")))), 201);

        JsonNode h = body(call(owner, firmA, GET(history(ram.getId()))));
        assertThat(h.path("count").asLong()).isEqualTo(3);
        assertThat(h.path("cancelled").asLong()).isEqualTo(1);
        assertThat(money(h.path("totalBilled"))).as("cancelled bill left out").isEqualTo(money(800));
        assertThat(money(h.path("openingDue"))).isEqualTo(money(700));
        JsonNode months = h.path("months");
        assertThat(months).hasSize(2);
        assertThat(months.get(0).path("month").asString()).isEqualTo("2026-10");
        assertThat(months.get(0).path("count").asLong()).isEqualTo(2);
        assertThat(months.get(0).path("cancelled").asLong()).isEqualTo(1);
        assertThat(money(months.get(0).path("total"))).isEqualTo(money(300));
        assertThat(months.get(1).path("month").asString()).isEqualTo("2026-09");
        assertThat(months.get(1).path("count").asLong()).isEqualTo(1);
        assertThat(money(months.get(1).path("total"))).isEqualTo(money(500));

        // October's bills, newest first: the cancelled one, then the part-paid one.
        JsonNode oct = body(call(cashier, firmA, GET(history(ram.getId()) + "/2026-10")));
        assertThat(ids(oct)).containsExactly(octCancelled, octPart);
        assertThat(oct.get(0).path("status").asString()).isEqualTo("CANCELLED");
        assertThat(money(oct.get(0).path("totalAmount"))).isEqualTo(money(400));
        JsonNode part = oct.get(1);
        assertThat(part.path("status").asString()).isEqualTo("ACTIVE");
        assertThat(money(part.path("totalAmount"))).isEqualTo(money(300));
        assertThat(money(part.path("paidAmount"))).isEqualTo(money(100));
        assertThat(money(part.path("dueAmount"))).isEqualTo(money(200));
        assertThat(part.path("createdByName").asString()).isEqualTo(cashier.getName());
        assertThat(Instant.parse(part.path("createdAt").asString())).isEqualTo(at(10, 1, 0, 30));
        assertThat(part.path("billNumber").asString()).isNotBlank();

        JsonNode sep = body(call(cashier, firmA, GET(history(ram.getId()) + "/2026-09")));
        assertThat(ids(sep)).containsExactly(sept);
        assertThat(money(sep.get(0).path("dueAmount"))).isEqualTo(money(0));
        assertThat(sep.get(0).path("createdByName").asString()).isEqualTo(owner.getName());
        assertThat(body(call(cashier, firmA, GET(history(ram.getId()) + "/2026-08")))).isEmpty();
        assertThat(status(call(cashier, firmA, GET(history(ram.getId()) + "/2026-13")))).isEqualTo(400);
        assertThat(status(call(cashier, firmA, GET(history(ram.getId()) + "/latest")))).isEqualTo(400);

        // A customer with no bills: nothing, and no months.
        JsonNode none = body(call(owner, firmA, GET(history(newCustomer(firmA, "New Buyer").getId()))));
        assertThat(none.path("count").asLong()).isZero();
        assertThat(money(none.path("totalBilled"))).isEqualTo(money(0));
        assertThat(none.path("months")).isEmpty();
    }

    @Test
    void billHistory_staysInItsFirm() throws Exception {
        Customer ram = newCustomer(firmA, "Ram Traders");
        bill(owner, firmA, ram.getId(), product(firmA, "Atta", 100, 100, null), 1, 0, at(10, 5, 11, 0));
        bill(owner, firmB, customerB.getId(), product(firmB, "Atta", 100, 100, null), 2, 0, at(10, 5, 11, 0));

        // Firm B's own customer: only firm B's bill.
        JsonNode b = body(call(owner, firmB, GET(history(customerB.getId()))));
        assertThat(b.path("count").asLong()).isEqualTo(1);
        assertThat(money(b.path("totalBilled"))).isEqualTo(money(200));

        // Firm A's customer asked for from firm B (same owner) or firm C (another owner): not found.
        for (String url : List.of(history(ram.getId()), history(ram.getId()) + "/2026-10")) {
            assertThat(status(call(owner, firmB, GET(url)))).as("owner in B: " + url).isEqualTo(404);
            assertThat(status(call(otherOwner, firmC, GET(url)))).as("other owner in C: " + url).isEqualTo(404);
            assertThat(status(call(mixed, firmB, GET(url)))).as("manager in B: " + url).isEqualTo(404);
        }
    }

    @Test
    void billHistory_needsBothCustomersViewAndBillsView() throws Exception {
        Customer ram = newCustomer(firmA, "Ram Traders");
        bill(owner, firmA, ram.getId(), product(firmA, "Atta", 100, 100, null), 1, 0, at(10, 5, 11, 0));
        List<String> urls = List.of(history(ram.getId()), history(ram.getId()) + "/2026-10");

        // Every role that sees customers sees bills too (Cashier, Accountant, Manager).
        for (FirmRole role : List.of(FirmRole.CASHIER, FirmRole.ACCOUNTANT, FirmRole.MANAGER)) {
            User u = user("staff-" + role.name().toLowerCase(Locale.ROOT), role.toRole(), owner);
            member(firmA, u, role);
            for (String url : urls) assertThat(status(call(u, firmA, GET(url)))).as(role + " " + url).isEqualTo(200);
        }
        // An Inventory Manager sees neither.
        User stock = user("stock", FirmRole.INVENTORY_MANAGER.toRole(), owner);
        member(firmA, stock, FirmRole.INVENTORY_MANAGER);
        for (String url : urls) assertThat(status(call(stock, firmA, GET(url)))).as("Inventory Manager " + url).isEqualTo(403);

        // As if a role could see customers but not bills (the Inventory Manager's account, given
        // these permissions by hand): the customer opens, their bills don't.
        UsernamePasswordAuthenticationToken customersOnly = signedIn(stock, Permission.CUSTOMERS_VIEW);
        assertThat(status(mvc.perform(get("/api/v1/customers/" + ram.getId()).with(authentication(customersOnly))).andReturn()))
                .isEqualTo(200);
        for (String url : urls) {
            assertThat(status(mvc.perform(get(url).with(authentication(customersOnly))).andReturn()))
                    .as("CUSTOMERS_VIEW without BILLS_VIEW: " + url).isEqualTo(403);
            assertThat(status(mvc.perform(get(url).with(authentication(signedIn(stock, Permission.BILLS_VIEW)))).andReturn()))
                    .as("BILLS_VIEW without CUSTOMERS_VIEW: " + url).isEqualTo(403);
            assertThat(status(mvc.perform(get(url)
                    .with(authentication(signedIn(stock, Permission.CUSTOMERS_VIEW, Permission.BILLS_VIEW)))).andReturn()))
                    .as("both: " + url).isEqualTo(200);
        }
    }

    /** {@code u} working in firm A with only these permissions. */
    private UsernamePasswordAuthenticationToken signedIn(User u, Permission... permissions) {
        List<SimpleGrantedAuthority> granted = new ArrayList<>();
        granted.add(new SimpleGrantedAuthority(Permission.FIRM_MEMBER.name()));
        granted.add(new SimpleGrantedAuthority("ROLE_INVENTORY_MANAGER"));
        for (Permission p : permissions) granted.add(new SimpleGrantedAuthority(p.name()));
        return new UsernamePasswordAuthenticationToken(new UserPrincipal(u.getId(), firmA.getId(), "INVENTORY_MANAGER", false), null, granted);
    }
}
