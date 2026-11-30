package com.server.multifirm;

import tools.jackson.databind.JsonNode;
import com.server.model.Customer;
import com.server.model.FirmRole;
import com.server.model.Shop;
import com.server.model.User;
import com.server.security.AccessCache;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MvcResult;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.*;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

/**
 * Deleted Bills on the Bills page (29 Oct 2026). A deleted bill is gone from {@code bills}; its
 * activity entry keeps a full copy (each line with its unit and line total, every amount, each
 * payment and return with who took it, who made and last edited it) and who deleted it, when and
 * why. {@code GET /bills/deleted} lists the firm's deleted bills, newest first, a page at a time,
 * found by bill number or customer; {@code GET /bills/deleted/{id}} opens one with its history.
 * Only the Owner and a Manager (BILLS_DELETE), only in the selected firm, and a firm whose plan has
 * ended can still look. An entry from before the full copy still opens with what it kept. Why the
 * bill is deleted must be said (30 Oct 2026): 3 to 300 characters once trimmed, else 400 and
 * nothing is deleted.
 * <p>
 * Firm A: owner O, cashier S, and a Manager added here. Firm B is O's too (M is its Manager);
 * firm C is another owner's. Expiry is enforced, as in ExpiredFirmReadOnlyTest (one server for both).
 */
@TestPropertySource(properties = {"app.subscriptions.enforce-expiry=true"})
class DeletedBillsTest extends VerifyFixtures {

    private static final String LIST = "/api/v1/bills/deleted";

    @Autowired private AccessCache accessCache;

    private static int status(MvcResult r) {
        return r.getResponse().getStatus();
    }

    private static BigDecimal money(JsonNode n) {
        return n.decimalValue().stripTrailingZeros();
    }

    private static BigDecimal money(long v) {
        return BigDecimal.valueOf(v).stripTrailingZeros();
    }

    private User staff(Shop firm, FirmRole role) {
        User u = user("staff-" + role.name().toLowerCase(Locale.ROOT), role.toRole(), owner);
        member(firm, u, role);
        return u;
    }

    /** A bill of {@code qty} x the product for the customer, nothing paid, made by {@code who}. */
    private JsonNode bill(User who, Shop firm, Long customerId, long product, int qty) throws Exception {
        Map<String, Object> req = new HashMap<>();
        req.put("customerId", customerId);
        req.put("items", List.of(Map.of("productId", product, "quantity", qty)));
        req.put("paidAmount", 0);
        MvcResult r = call(who, firm, post("/api/v1/bills"), req);
        assertStatus(r, 201);
        return body(r);
    }

    /** Deletes the bill, saying why (required since 30 Oct 2026). */
    private void deleteBill(User who, Shop firm, long billId, String reason) throws Exception {
        assertStatus(call(who, firm, delete("/api/v1/bills/" + billId), Map.of("reason", reason)), 204);
    }

    /** A delete refused for its reason: 400 with {@code error}, and the bill is still there. */
    private void refused(MvcResult r, String error, long billId) throws Exception {
        assertStatus(r, 400);
        assertThat(body(r).path("error").asString()).isEqualTo(error);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM bills WHERE id = ?", Integer.class, billId)).isOne();
    }

    /** The deleted bill's entry id, from the firm's list. */
    private long entryOf(User who, Shop firm, String billNumber) throws Exception {
        for (JsonNode row : body(call(who, firm, GET(LIST).param("size", "50"))).path("content")) {
            if (billNumber.equals(row.path("billNumber").asString())) return row.path("id").asLong();
        }
        throw new AssertionError(billNumber + " is not in the deleted bills of " + firm.getName());
    }

    private static List<String> numbers(JsonNode list) {
        List<String> out = new ArrayList<>();
        for (JsonNode row : list.path("content")) out.add(row.path("billNumber").asString());
        return out;
    }

    @Test
    void theOwnerAndAManager_seeADeletedBill_withEverythingItHad() throws Exception {
        User manager = staff(firmA, FirmRole.MANAGER);
        Customer ram = newCustomer(firmA, "Ram Traders");
        MvcResult atta = call(owner, firmA, post("/api/v1/products"),
                Map.of("name", "Atta " + run, "sellingPrice", 40, "stockQuantity", 100, "unit", "kg"));
        assertStatus(atta, 201);
        long attaId = body(atta).path("id").asLong();
        long maggi = product(firmA, "Maggi", 12, 100, null);

        // The Manager makes it: 2.5 kg Atta and 3 Maggi, 10% off, Rs 50 paid in cash.
        Map<String, Object> req = new HashMap<>();
        req.put("customerId", ram.getId());
        req.put("items", List.of(Map.of("productId", attaId, "quantity", 2.5), Map.of("productId", maggi, "quantity", 3)));
        req.put("discountAmount", 10);
        req.put("discountType", "PERCENT");
        req.put("paidAmount", 50);
        req.put("paymentMode", "CASH");
        MvcResult made = call(manager, firmA, post("/api/v1/bills"), req);
        assertStatus(made, 201);
        long billId = body(made).path("id").asLong();
        String number = body(made).path("billNumber").asString();

        // The owner takes Rs 20 by UPI, edits it (4 Maggi) and takes one Maggi back.
        assertStatus(call(owner, firmA, post("/api/v1/bills/" + billId + "/payments"), Map.of("amount", 20, "paymentMode", "UPI")), 201);
        assertStatus(call(owner, firmA, put("/api/v1/bills/" + billId), Map.of("customerId", ram.getId(),
                "items", List.of(Map.of("productId", attaId, "quantity", 2.5), Map.of("productId", maggi, "quantity", 4)))), 200);
        JsonNode edited = body(call(owner, firmA, GET("/api/v1/bills/" + billId)));
        long maggiLine = 0;
        for (JsonNode i : edited.path("items")) if (i.path("productId").asLong() == maggi) maggiLine = i.path("id").asLong();
        assertStatus(call(owner, firmA, post("/api/v1/bills/" + billId + "/returns"), Map.of(
                "items", List.of(Map.of("billItemId", maggiLine, "quantity", 1)), "reason", "Torn pack")), 201);
        JsonNode before = body(call(owner, firmA, GET("/api/v1/bills/" + billId)));

        // A reason over 300 characters is refused, and nothing is deleted.
        refused(call(manager, firmA, delete("/api/v1/bills/" + billId), Map.of("reason", "x".repeat(301))),
                "Keep the reason to 300 characters", billId);

        // The Manager deletes it, saying why.
        deleteBill(manager, firmA, billId, "  Customer cancelled the order  ");
        assertThat(status(call(owner, firmA, GET("/api/v1/bills/" + billId)))).isEqualTo(404);

        // Listed for the Owner, and for the Manager.
        for (User who : List.of(owner, manager)) {
            JsonNode list = body(call(who, firmA, GET(LIST)));
            assertThat(list.path("totalElements").asLong()).isOne();
            JsonNode row = list.path("content").get(0);
            assertThat(row.path("billId").asLong()).isEqualTo(billId);
            assertThat(row.path("billNumber").asString()).isEqualTo(number);
            assertThat(row.path("customerName").asString()).isEqualTo(ram.getName());
            assertThat(money(row.path("totalAmount"))).isEqualTo(money(before.path("totalAmount")));
            assertThat(row.path("createdByName").asString()).isEqualTo(manager.getName());
            assertThat(row.path("createdAt").asString()).isNotBlank();
            assertThat(row.path("deletedByName").asString()).isEqualTo(manager.getName());
            assertThat(row.path("deletedByRole").asString()).isEqualTo("MANAGER");
            assertThat(Instant.parse(row.path("deletedAt").asString())).isBetween(Instant.now().minusSeconds(60), Instant.now());
        }

        // Opened, by either: the whole bill as it was, read-only.
        long entry = entryOf(owner, firmA, number);
        for (User who : List.of(owner, manager)) {
            JsonNode d = body(call(who, firmA, GET(LIST + "/" + entry)));
            assertThat(d.path("id").asLong()).isEqualTo(entry);
            assertThat(d.path("billId").asLong()).isEqualTo(billId);
            assertThat(d.path("fullCopy").asBoolean()).isTrue();
            assertThat(d.path("deletedByName").asString()).isEqualTo(manager.getName());
            assertThat(d.path("deletedByRole").asString()).isEqualTo("MANAGER");
            assertThat(d.path("deletedAt").asString()).isNotBlank();
            assertThat(d.path("reason").asString()).isEqualTo("Customer cancelled the order");

            JsonNode b = d.path("bill");
            assertThat(b.path("billNumber").asString()).isEqualTo(number);
            assertThat(b.path("status").asString()).isEqualTo("ACTIVE");
            assertThat(b.path("customerName").asString()).isEqualTo(ram.getName());
            assertThat(b.path("warehouseName").asString()).isNotBlank();
            assertThat(b.path("createdByName").asString()).isEqualTo(manager.getName());
            assertThat(b.path("createdAt").asString()).isEqualTo(before.path("createdAt").asString());
            assertThat(b.path("editedByName").asString()).isEqualTo(owner.getName());
            assertThat(b.path("editedAt").asString()).isNotBlank();
            for (String amount : List.of("subtotal", "discountAmount", "taxAmount", "totalAmount", "paidAmount",
                    "dueAmount", "returnedAmount", "refundedAmount")) {
                assertThat(money(b.path(amount))).as(amount).isEqualTo(money(before.path(amount)));
            }
            assertThat(money(b.path("discountAmount"))).isPositive();
            assertThat(money(b.path("returnedAmount"))).isPositive();

            // Each line: name, quantity with its unit, price, line total, and what came back.
            JsonNode items = b.path("items");
            assertThat(items).hasSize(2);
            JsonNode a = items.get(0);
            assertThat(a.path("productName").asString()).isEqualTo("Atta " + run);
            assertThat(money(a.path("quantity"))).isEqualTo(new BigDecimal("2.5"));
            assertThat(a.path("unit").asString()).isEqualTo("kg");
            assertThat(money(a.path("unitPrice"))).isEqualTo(money(40));
            assertThat(money(a.path("totalPrice"))).isEqualTo(money(100));
            JsonNode m = items.get(1);
            assertThat(m.path("productName").asString()).startsWith("Maggi");
            assertThat(money(m.path("quantity"))).isEqualTo(money(4));
            assertThat(m.path("unit").asString())
                    .isEqualTo(jdbc.queryForObject("SELECT unit FROM products WHERE id = ?", String.class, maggi));
            assertThat(money(m.path("totalPrice"))).isEqualTo(money(48));
            assertThat(money(m.path("returnedQuantity"))).isEqualTo(money(1));

            // Each payment: amount, mode, when and who took it.
            JsonNode payments = b.path("payments");
            assertThat(payments).hasSize(2);
            assertThat(money(payments.get(0).path("amount"))).isEqualTo(money(50));
            assertThat(payments.get(0).path("paymentMode").asString()).isEqualTo("CASH");
            assertThat(payments.get(0).path("receivedByName").asString()).isEqualTo(manager.getName());
            assertThat(payments.get(0).path("paidAt").asString()).isNotBlank();
            assertThat(money(payments.get(1).path("amount"))).isEqualTo(money(20));
            assertThat(payments.get(1).path("paymentMode").asString()).isEqualTo("UPI");
            assertThat(payments.get(1).path("receivedByName").asString()).isEqualTo(owner.getName());

            // The return: its number, what came back, why and who took it.
            JsonNode returns = b.path("returns");
            assertThat(returns).hasSize(1);
            assertThat(returns.get(0).path("returnNumber").asString()).isEqualTo(before.path("returns").get(0).path("returnNumber").asString());
            assertThat(returns.get(0).path("reason").asString()).isEqualTo("Torn pack");
            assertThat(returns.get(0).path("createdByName").asString()).isEqualTo(owner.getName());
            assertThat(returns.get(0).path("items").get(0).path("productName").asString()).startsWith("Maggi");

            // Its history, oldest first, ending with the delete.
            List<String> steps = new ArrayList<>();
            for (JsonNode h : d.path("history")) steps.add(h.path("action").asString() + " " + h.path("actorName").asString());
            assertThat(steps).containsExactly(
                    "BILL_CREATED " + manager.getName(),
                    "BILL_PAYMENT " + owner.getName(),
                    "BILL_EDITED " + owner.getName(),
                    "BILL_RETURN " + owner.getName(),
                    "BILL_DELETED " + manager.getName());
        }

        // The entry's own fields say the reason, and the discount in rupees (not "13.6%").
        String changes = jdbc.queryForObject("SELECT changes FROM audit_log WHERE id = ?", String.class, entry);
        Map<String, String> was = new HashMap<>();
        for (JsonNode c : json.readTree(changes)) was.put(c.path("field").asString(), c.path("from").asString());
        assertThat(was).containsEntry("Reason", "Customer cancelled the order")
                .containsEntry("Discount", "Rs 13.60");
    }

    @Test
    void theReason_mustBeGiven_3To300Characters_elseNothingIsDeleted() throws Exception {
        // The owner (30 Oct 2026): "It should be a mandatory box which must be filled: why you removed the bill."
        long product = product(firmA, "Sugar", 50, 100, null);
        JsonNode b = bill(owner, firmA, customerA.getId(), product, 4);
        long billId = b.path("id").asLong();
        String url = "/api/v1/bills/" + billId;
        BigDecimal dueBefore = customerDue(customerA.getId());
        int stockBefore = stock(product);

        // No body, no reason, an empty or blank one, or under 3 characters once trimmed.
        String why = "Say why this bill is being deleted";
        refused(call(owner, firmA, delete(url)), why, billId);
        refused(call(owner, firmA, delete(url), Map.of()), why, billId);
        Map<String, Object> none = new HashMap<>();
        none.put("reason", null);
        refused(call(owner, firmA, delete(url), none), why, billId);
        for (String reason : List.of("", "   ", "ab", "  ab  ", "\t\n")) {
            refused(call(owner, firmA, delete(url), Map.of("reason", reason)), why, billId);
        }
        // Over 300 characters once trimmed.
        refused(call(owner, firmA, delete(url), Map.of("reason", "y".repeat(301))), "Keep the reason to 300 characters", billId);
        // Nothing changed: the customer's due, the stock, and no entry in the log.
        assertThat(customerDue(customerA.getId())).isEqualByComparingTo(dueBefore);
        assertThat(stock(product)).isEqualTo(stockBefore);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM audit_log WHERE shop_id = ? AND action = 'BILL_DELETED' AND entity_id = ?",
                Integer.class, firmA.getId(), billId)).isZero();
        // A Cashier is refused for not being allowed, whatever the reason.
        assertThat(status(call(cashier, firmA, delete(url)))).isEqualTo(403);
        assertThat(status(call(cashier, firmA, delete(url), Map.of("reason", "Made twice")))).isEqualTo(403);

        // Three characters will do (Hindi too), and so will 300; it's kept trimmed.
        deleteBill(owner, firmA, billId, "  abc  ");
        assertThat(body(call(owner, firmA, GET(LIST + "/" + entryOf(owner, firmA, b.path("billNumber").asString()))))
                .path("reason").asString()).isEqualTo("abc");
        JsonNode hindi = bill(owner, firmA, customerA.getId(), product, 1);
        deleteBill(owner, firmA, hindi.path("id").asLong(), "गलत");
        assertThat(body(call(owner, firmA, GET(LIST + "/" + entryOf(owner, firmA, hindi.path("billNumber").asString()))))
                .path("reason").asString()).isEqualTo("गलत");
        JsonNode longest = bill(owner, firmA, customerA.getId(), product, 1);
        deleteBill(owner, firmA, longest.path("id").asLong(), "z".repeat(300));
        assertThat(body(call(owner, firmA, GET(LIST + "/" + entryOf(owner, firmA, longest.path("billNumber").asString()))))
                .path("reason").asString()).hasSize(300);
        assertThat(customerDue(customerA.getId())).isEqualByComparingTo(dueBefore.subtract(BigDecimal.valueOf(200)));
    }

    @Test
    void onlyThoseWhoMayDeleteBills_seeThem() throws Exception {
        long product = product(firmA, "Salt", 20, 100, null);
        JsonNode b = bill(owner, firmA, customerA.getId(), product, 2);
        deleteBill(owner, firmA, b.path("id").asLong(), "Wrong customer");
        long entry = entryOf(owner, firmA, b.path("billNumber").asString());
        assertThat(body(call(owner, firmA, GET(LIST + "/" + entry))).path("reason").asString()).isEqualTo("Wrong customer");

        assertThat(status(call(staff(firmA, FirmRole.MANAGER), firmA, GET(LIST)))).isEqualTo(200);
        for (FirmRole role : List.of(FirmRole.CASHIER, FirmRole.ACCOUNTANT, FirmRole.INVENTORY_MANAGER)) {
            User u = staff(firmA, role);
            assertThat(status(call(u, firmA, GET(LIST)))).as(role + " list").isEqualTo(403);
            assertThat(status(call(u, firmA, GET(LIST + "/" + entry)))).as(role + " one").isEqualTo(403);
        }
        // The fixture's cashier too; and "/deleted" is never read as a bill id (403, not 400).
        assertThat(status(call(cashier, firmA, GET(LIST)))).isEqualTo(403);
        assertThat(status(call(cashier, firmA, GET(LIST + "/" + entry)))).isEqualTo(403);
        // Live bills still open as before, at /bills/{id}.
        long live = bill(owner, firmA, customerA.getId(), product, 1).path("id").asLong();
        assertThat(status(call(cashier, firmA, GET("/api/v1/bills/" + live)))).isEqualTo(200);
        if (live != entry) {
            assertThat(status(call(owner, firmA, GET(LIST + "/" + live)))).as("a live bill isn't a deleted one").isEqualTo(404);
        }
        assertThat(status(call(owner, firmA, GET(LIST + "/abc")))).isEqualTo(400);
    }

    @Test
    void anotherFirmsDeletedBill_isNotFound() throws Exception {
        JsonNode inB = bill(owner, firmB, customerB.getId(), product(firmB, "Oil", 150, 10, null), 1);
        deleteBill(owner, firmB, inB.path("id").asLong(), "Wrong firm");
        long entryB = entryOf(owner, firmB, inB.path("billNumber").asString());
        JsonNode inA = bill(owner, firmA, customerA.getId(), product(firmA, "Oil", 150, 10, null), 1);
        deleteBill(owner, firmA, inA.path("id").asLong(), "Made twice");

        // Firm B's own Manager sees it; from firm A (the same owner) or firm C it's not found.
        assertThat(status(call(mixed, firmB, GET(LIST + "/" + entryB)))).isEqualTo(200);
        assertThat(status(call(owner, firmA, GET(LIST + "/" + entryB)))).isEqualTo(404);
        assertThat(status(call(otherOwner, firmC, GET(LIST + "/" + entryB)))).isEqualTo(404);
        // M is only a Cashier in A.
        assertThat(status(call(mixed, firmA, GET(LIST + "/" + entryB)))).isEqualTo(403);

        // Each firm's list has only its own.
        assertThat(numbers(body(call(owner, firmA, GET(LIST))))).containsExactly(inA.path("billNumber").asString());
        assertThat(numbers(body(call(owner, firmB, GET(LIST))))).containsExactly(inB.path("billNumber").asString());
        assertThat(body(call(otherOwner, firmC, GET(LIST))).path("totalElements").asLong()).isZero();
    }

    @Test
    void newestFirst_aPageAtATime_andFoundByNumberOrCustomer() throws Exception {
        long product = product(firmA, "Rice", 60, 100, null);
        Customer ram = newCustomer(firmA, "Ram Traders");
        Customer shyam = newCustomer(firmA, "Shyam Stores");
        List<String> deleted = new ArrayList<>();
        for (Customer c : List.of(ram, shyam, ram)) {
            JsonNode b = bill(owner, firmA, c.getId(), product, 1);
            deleteBill(owner, firmA, b.path("id").asLong(), "Made twice");
            deleted.add(b.path("billNumber").asString());
        }

        JsonNode first = body(call(owner, firmA, GET(LIST).param("page", "0").param("size", "2")));
        assertThat(first.path("totalElements").asLong()).isEqualTo(3);
        assertThat(first.path("size").asInt()).isEqualTo(2);
        assertThat(numbers(first)).containsExactly(deleted.get(2), deleted.get(1));
        JsonNode second = body(call(owner, firmA, GET(LIST).param("page", "1").param("size", "2")));
        assertThat(numbers(second)).containsExactly(deleted.get(0));
        assertThat(numbers(body(call(owner, firmA, GET(LIST).param("page", "2").param("size", "2"))))).isEmpty();
        // Never more than 50 at once.
        assertThat(body(call(owner, firmA, GET(LIST).param("size", "5000"))).path("size").asInt()).isEqualTo(50);

        // By bill number, by customer (any case), and nothing for a stranger.
        assertThat(numbers(body(call(owner, firmA, GET(LIST).param("q", deleted.get(1))))))
                .containsExactly(deleted.get(1));
        assertThat(numbers(body(call(owner, firmA, GET(LIST).param("q", "ram traders")))))
                .containsExactly(deleted.get(2), deleted.get(0));
        JsonNode none = body(call(owner, firmA, GET(LIST).param("q", "Nobody here")));
        assertThat(none.path("totalElements").asLong()).isZero();
        assertThat(none.path("content")).isEmpty();
        // A % or _ is looked for as itself.
        assertThat(body(call(owner, firmA, GET(LIST).param("q", "%"))).path("totalElements").asLong()).isZero();
    }

    @Test
    void anOlderEntry_withFewerFields_stillOpens() throws Exception {
        // Deleted before the full copy (29 Oct 2026): the bill's fields as text, no copy.
        long oldBill = 900_000_000L + new Random().nextInt(90_000_000);
        String changes = json.writeValueAsString(List.of(
                change("Bill", "B-OLD-" + run), change("Customer", "Ram Traders " + run), change("Godown", "Main"),
                change("Items", "Atta × 2 @ Rs 400, Maggi, family pack × 5 @ Rs 52"),
                change("Discount", "Rs 40"), change("Total", "Rs 1,020"), change("Paid", "Rs 100"),
                change("Due", "Rs 920"), change("Status", "Active"),
                change("Payments", "Rs 100 Cash on 20 Oct 2026, 3:15 pm by Imran, Rs 0.50 UPI on 21 Oct 2026, 10:05 am"),
                change("Made by", "Imran"), change("Made on", "19 Oct 2026, 11:00 am")));
        insertEntry(oldBill, "B-OLD-" + run + " · Ram Traders " + run + " · Rs 1,020", changes,
                Instant.now().minus(Duration.ofDays(5)));
        // Its history: who edited it before.
        jdbc.update("""
                INSERT INTO audit_log (user_id, shop_id, actor_name, actor_role, area, action, entity_type, entity_id,
                                       details, changes, performed_at)
                VALUES (?, ?, 'Lakshya', 'OWNER', 'BILLS', 'BILL_EDITED', 'BILL', ?, 'edited', NULL, ?)
                """, owner.getId(), firmA.getId(), oldBill, Timestamp.from(Instant.now().minus(Duration.ofDays(6))));
        // The oldest kind: only the summary.
        long oldest = oldBill + 1;
        insertEntry(oldest, "B-OLDEST-" + run + " · Walk-in · Rs 500", null, Instant.now().minus(Duration.ofDays(9)));

        JsonNode list = body(call(owner, firmA, GET(LIST)));
        assertThat(numbers(list)).containsExactly("B-OLD-" + run, "B-OLDEST-" + run);
        JsonNode row = list.path("content").get(0);
        assertThat(row.path("customerName").asString()).isEqualTo("Ram Traders " + run);
        assertThat(money(row.path("totalAmount"))).isEqualTo(money(1020));
        assertThat(row.path("createdByName").asString()).isEqualTo("Imran");
        assertThat(row.path("createdAt").asString()).isEqualTo("2026-10-19T05:30:00Z");
        assertThat(row.path("deletedByName").asString()).isEqualTo("Lakshya");
        JsonNode oldestRow = list.path("content").get(1);
        assertThat(oldestRow.path("customerName").asString()).isEqualTo("Walk-in");
        assertThat(money(oldestRow.path("totalAmount"))).isEqualTo(money(500));

        JsonNode d = body(call(owner, firmA, GET(LIST + "/" + row.path("id").asLong())));
        assertThat(d.path("fullCopy").asBoolean()).isFalse();
        assertThat(d.path("billId").asLong()).isEqualTo(oldBill);
        // Deleted before the reason was required (30 Oct 2026), with none: none shown.
        assertThat(d.path("reason").isNull() || d.path("reason").isMissingNode()).isTrue();
        JsonNode b = d.path("bill");
        assertThat(b.path("billNumber").asString()).isEqualTo("B-OLD-" + run);
        assertThat(b.path("status").asString()).isEqualTo("ACTIVE");
        assertThat(b.path("warehouseName").asString()).isEqualTo("Main");
        assertThat(money(b.path("discountAmount"))).isEqualTo(money(40));
        assertThat(money(b.path("totalAmount"))).isEqualTo(money(1020));
        assertThat(money(b.path("paidAmount"))).isEqualTo(money(100));
        assertThat(money(b.path("dueAmount"))).isEqualTo(money(920));
        assertThat(b.path("subtotal").isNull()).isTrue();
        assertThat(b.path("editedByName").asString()).isEqualTo("Lakshya");
        JsonNode items = b.path("items");
        assertThat(items).hasSize(2);
        assertThat(items.get(1).path("productName").asString()).isEqualTo("Maggi, family pack");
        assertThat(money(items.get(1).path("quantity"))).isEqualTo(money(5));
        assertThat(money(items.get(1).path("unitPrice"))).isEqualTo(money(52));
        assertThat(money(items.get(1).path("totalPrice"))).isEqualTo(money(260));
        assertThat(items.get(1).path("unit").isNull()).isTrue();
        JsonNode payments = b.path("payments");
        assertThat(payments).hasSize(2);
        assertThat(money(payments.get(0).path("amount"))).isEqualTo(money(100));
        assertThat(payments.get(0).path("paymentMode").asString()).isEqualTo("CASH");
        assertThat(payments.get(0).path("paidAt").asString()).isEqualTo("2026-10-20T09:45:00Z");
        assertThat(payments.get(0).path("receivedByName").asString()).isEqualTo("Imran");
        assertThat(money(payments.get(1).path("amount"))).isEqualTo(new BigDecimal("0.5"));
        assertThat(payments.get(1).path("receivedByName").isNull()).isTrue();
        assertThat(d.path("history")).hasSize(2);

        JsonNode o = body(call(owner, firmA, GET(LIST + "/" + oldestRow.path("id").asLong())));
        assertThat(o.path("fullCopy").asBoolean()).isFalse();
        assertThat(o.path("bill").path("billNumber").asString()).isEqualTo("B-OLDEST-" + run);
        assertThat(o.path("bill").path("customerName").asString()).isEqualTo("Walk-in");
        assertThat(money(o.path("bill").path("totalAmount"))).isEqualTo(money(500));
        assertThat(o.path("bill").path("items")).isEmpty();
        assertThat(o.path("bill").path("payments")).isEmpty();
    }

    private static Map<String, Object> change(String field, String from) {
        Map<String, Object> c = new LinkedHashMap<>();
        c.put("field", field);
        c.put("from", from);
        c.put("to", null);
        return c;
    }

    private void insertEntry(long billId, String details, String changes, Instant at) {
        jdbc.update("""
                INSERT INTO audit_log (user_id, shop_id, actor_name, actor_role, area, action, entity_type, entity_id,
                                       details, changes, performed_at)
                VALUES (?, ?, 'Lakshya', 'OWNER', 'BILLS', 'BILL_DELETED', 'BILL', ?, ?, ?, ?)
                """, owner.getId(), firmA.getId(), billId, details, changes, Timestamp.from(at));
    }
}
