package com.server.multifirm;

import tools.jackson.databind.JsonNode;
import com.server.model.Shop;
import com.server.model.User;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.servlet.mvc.method.RequestMappingInfo;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

import java.time.LocalDate;
import java.util.*;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

/**
 * The activity log (who did what, 25 Oct 2026): every create, edit, cancel and delete is
 * written with the person, their role, the firm and what changed, in the same transaction as
 * the change. There's no page for the log (decided 26 Oct 2026): a bill shows who did each thing
 * to it, the way an order shows who took it, to everyone who can see the bill.
 * <p>
 * Firm A: owner O, cashier S. M is a Cashier in A and a Manager in B.
 */
class ActivityLogTest extends VerifyFixtures {

    @Autowired @Qualifier("requestMappingHandlerMapping") private RequestMappingHandlerMapping mappings;

    // ───────────────────────────────────────────────────────────── helpers ──

    /** The firm's entries for {@code action} about {@code entityId} (any when null), newest first. */
    private List<Map<String, Object>> entries(Shop firm, String action, Long entityId) {
        return jdbc.queryForList("SELECT * FROM audit_log WHERE shop_id = ? AND action = ?"
                        + (entityId != null ? " AND entity_id = " + entityId : "") + " ORDER BY id DESC",
                firm.getId(), action);
    }

    private Map<String, Object> latest(Shop firm, String action, Long entityId) {
        List<Map<String, Object>> rows = entries(firm, action, entityId);
        assertThat(rows).as(action + " in " + firm.getName()).isNotEmpty();
        return rows.get(0);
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

    private MvcResult login(User u, String password, String ip) throws Exception {
        return mvc.perform(post("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("email", u.getEmail(), "password", password)))
                .with(r -> { r.setRemoteAddr(ip); return r; })).andReturn();
    }

    private static int status(MvcResult r) {
        return r.getResponse().getStatus();
    }

    // ─────────────────────────────────────────────────────────────── bills ──

    @Test
    void aBill_isLoggedFromStartToEnd_withWhoAndWhat() throws Exception {
        long product = product(firmA, "Maggi", 12, 50, null);

        // The cashier makes it: their name and their role in the firm.
        MvcResult made = call(cashier, firmA, post("/api/v1/bills"), Map.of("customerId", customerA.getId(),
                "items", List.of(Map.of("productId", product, "quantity", 5)), "paidAmount", 0));
        assertStatus(made, 201);
        long bill = body(made).path("id").asLong();
        Map<String, Object> created = latest(firmA, "BILL_CREATED", bill);
        assertThat(created.get("user_id")).isEqualTo(cashier.getId());
        assertThat(created.get("actor_name")).isEqualTo(cashier.getName());
        assertThat(created.get("actor_role")).isEqualTo("CASHIER");
        assertThat(created.get("area")).isEqualTo("BILLS");
        assertThat((String) created.get("details")).contains(body(made).path("billNumber").asString(), "Rs 60");
        assertThat(changes(created).get("Items").get(1)).contains("Maggi", "× 5", "Rs 12");

        // The owner takes a payment: what was paid and due before and after.
        assertStatus(call(owner, firmA, post("/api/v1/bills/" + bill + "/payments"),
                Map.of("amount", 20, "paymentMode", "UPI")), 201);
        Map<String, Object> paid = latest(firmA, "BILL_PAYMENT", bill);
        assertThat(paid.get("actor_role")).isEqualTo("OWNER");
        assertThat((String) paid.get("details")).startsWith("Rs 20 UPI");
        assertThat(changes(paid)).containsEntry("Paid", Arrays.asList("Rs 0", "Rs 20"))
                .containsEntry("Due", Arrays.asList("Rs 60", "Rs 40"));

        // An edit records the fields that changed.
        assertStatus(call(owner, firmA, put("/api/v1/bills/" + bill), Map.of("customerId", customerA.getId(),
                "items", List.of(Map.of("productId", product, "quantity", 6)))), 200);
        Map<String, List<String>> edit = changes(latest(firmA, "BILL_EDITED", bill));
        assertThat(edit.get("Items").get(0)).contains("× 5");
        assertThat(edit.get("Items").get(1)).contains("× 6");
        assertThat(edit).containsEntry("Total", Arrays.asList("Rs 60", "Rs 72"));

        // A cancel says who cancelled it (the audit had nothing for this), and where the customer's
        // payment went: since 1 Nov 2026 it comes off the bill and becomes their lump sum.
        assertStatus(call(owner, firmA, patch("/api/v1/bills/" + bill + "/cancel")), 200);
        Map<String, List<String>> cancelled = changes(latest(firmA, "BILL_CANCELLED", bill));
        assertThat(cancelled).containsEntry("Status", Arrays.asList("Active", "Cancelled"));
        assertThat(cancelled.get("Payment moved").get(1)).contains("Rs 20 to " + customerA.getName() + "'s lump sum");

        // The bill itself shows all of it, to the cashier too: who made it, edited it, took the
        // payment and cancelled it, and its history in order. The payment is the customer's now,
        // still marked with who took it.
        JsonNode detail = body(call(cashier, firmA, GET("/api/v1/bills/" + bill)));
        assertThat(detail.path("createdByName").asString()).isEqualTo(cashier.getName());
        assertThat(detail.path("editedByName").asString()).isEqualTo(owner.getName());
        assertThat(detail.path("cancelledByName").asString()).isEqualTo(owner.getName());
        assertThat(detail.path("cancelledAt").asString()).isNotBlank();
        assertThat(detail.path("payments").size()).isZero();
        JsonNode moved = body(call(owner, firmA, GET("/api/v1/customers/" + customerA.getId() + "/payments"))).get(0);
        assertThat(moved.path("amount").decimalValue()).isEqualByComparingTo("20");
        assertThat(moved.path("receivedByName").asString()).isEqualTo(owner.getName());
        List<String> steps = new ArrayList<>();
        for (JsonNode h : detail.path("history")) steps.add(h.path("actorName").asString() + " " + h.path("label").asString());
        assertThat(steps).containsExactly(
                cashier.getName() + " created a bill",
                owner.getName() + " took a payment on a bill",
                owner.getName() + " edited a bill",
                owner.getName() + " cancelled a bill");
        JsonNode editChanges = detail.path("history").get(2).path("changes");
        assertThat(editChanges.findValuesAsString("field")).contains("Items", "Total");

        // The bills list carries who edited and who cancelled, without the history.
        JsonNode list = body(call(cashier, firmA, GET("/api/v1/bills").param("size", "100")));
        JsonNode row = null;
        for (JsonNode b : list.path("content")) if (b.path("id").asLong() == bill) row = b;
        assertThat(row).isNotNull();
        assertThat(row.path("editedByName").asString()).isEqualTo(owner.getName());
        assertThat(row.path("cancelledByName").asString()).isEqualTo(owner.getName());
        assertThat(row.path("history").isNull() || row.path("history").isMissingNode()).isTrue();
    }

    @Test
    void aCancelledPurchase_saysWhoCancelledIt() throws Exception {
        long supplier = supplier(firmA, "Salt Co");
        long product = product(firmA, "Salt", 20, 10, null);
        long purchase = duePurchase(firmA, supplier, product, 5, 15).path("id").asLong();
        assertStatus(call(owner, firmA, patch("/api/v1/purchases/" + purchase + "/cancel")), 200);
        JsonNode list = body(call(owner, firmA, GET("/api/v1/purchases"))).path("content");
        JsonNode row = null;
        for (JsonNode p : list) if (p.path("id").asLong() == purchase) row = p;
        assertThat(row).isNotNull();
        assertThat(row.path("createdByName").asString()).isEqualTo(owner.getName());
        assertThat(row.path("cancelledByName").asString()).isEqualTo(owner.getName());
    }

    @Test
    void aDeletedBill_keepsEverythingInTheLog_whoTookEachPaymentIncluded() throws Exception {
        long product = product(firmA, "Atta", 400, 20, null);
        JsonNode bill = dueBill(firmA, customerA.getId(), product, 1);
        long id = bill.path("id").asLong();
        assertStatus(call(owner, firmA, post("/api/v1/bills/" + id + "/payments"), Map.of("amount", 100, "paymentMode", "CASH")), 201);

        assertStatus(call(owner, firmA, delete("/api/v1/bills/" + id), Map.of("reason", "Made twice")), 204);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM bills WHERE id = ?", Integer.class, id)).isZero();
        Map<String, List<String>> was = changes(latest(firmA, "BILL_DELETED", id));
        assertThat(was.get("Reason").get(0)).isEqualTo("Made twice");
        assertThat(was.get("Bill").get(0)).isEqualTo(bill.path("billNumber").asString());
        assertThat(was.get("Items").get(0)).contains("Atta");
        assertThat(was.get("Payments").get(0)).contains("Rs 100 Cash", "by " + owner.getName());
        assertThat(was.get("Made by").get(0)).isEqualTo(owner.getName());
        assertThat(was.values()).allSatisfy(v -> assertThat(v.get(1)).isNull());
    }

    @Test
    void aRefusedChange_leavesNoEntry() throws Exception {
        long product = product(firmA, "Salt", 20, 10, null);
        long bill = dueBill(firmA, customerA.getId(), product, 1).path("id").asLong();
        MvcResult tooMuch = call(owner, firmA, post("/api/v1/bills/" + bill + "/payments"), Map.of("amount", 500, "paymentMode", "CASH"));
        assertThat(status(tooMuch)).isEqualTo(400);
        assertThat(entries(firmA, "BILL_PAYMENT", bill)).isEmpty();
    }

    // ───────────────────────────────────────────── setup records and money ──

    @Test
    void edits_recordBeforeAndAfter_andDeletesKeepWhatWasThere() throws Exception {
        long product = product(firmA, "Oil", 150, 5, null);
        String name = jdbc.queryForObject("SELECT name FROM products WHERE id = ?", String.class, product);
        assertThat(changes(latest(firmA, "PRODUCT_CREATED", product))).containsEntry("Opening stock", Arrays.asList(null, "5"));

        assertStatus(call(owner, firmA, put("/api/v1/products/" + product), Map.of("name", name, "sellingPrice", 155)), 200);
        assertThat(changes(latest(firmA, "PRODUCT_EDITED", product)))
                .containsExactly(Map.entry("Selling price", Arrays.asList("Rs 150", "Rs 155")));

        // Saving with nothing changed adds nothing.
        int before = entries(firmA, "PRODUCT_EDITED", product).size();
        assertStatus(call(owner, firmA, put("/api/v1/products/" + product), Map.of("name", name, "sellingPrice", 155)), 200);
        assertThat(entries(firmA, "PRODUCT_EDITED", product)).hasSize(before);

        // A customer renamed.
        MvcResult c = call(owner, firmA, post("/api/v1/customers"), Map.of("name", "Ram Traders " + run));
        assertThat(status(c)).isIn(200, 201);
        long customer = body(c).path("id").asLong();
        assertStatus(call(owner, firmA, put("/api/v1/customers/" + customer), Map.of("name", "Ram Traders & Sons " + run)), 200);
        assertThat(changes(latest(firmA, "CUSTOMER_EDITED", customer)).get("Name"))
                .containsExactly("Ram Traders " + run, "Ram Traders & Sons " + run);

    }

    @Test
    void stockAdjustments_sayWhichGodownAndTheCountBeforeAndAfter() throws Exception {
        long product = product(firmA, "Sugar", 45, 10, null);
        assertStatus(call(owner, firmA, post("/api/v1/inventory/adjust"),
                Map.of("productId", product, "quantityChange", -3, "reason", "damaged")), 200);
        Map<String, Object> row = latest(firmA, "STOCK_ADJUSTED", product);
        assertThat((String) row.get("details")).contains("-3", "(damaged)");
        assertThat(changes(row).values()).containsExactly(Arrays.asList("10", "7"));
    }

    // ──────────────────────────────────────────────────── staff and sign-in ──

    @Test
    void staffChanges_appearInEachFirmTheyTouch() throws Exception {
        // M: Cashier in A, Manager in B. Only B's role changes, so only B's log has it.
        assertStatus(call(owner, null, put("/api/v1/people/" + mixed.getId() + "/firms"), Map.of("firms", List.of(
                Map.of("shopId", firmA.getId(), "role", "CASHIER"), Map.of("shopId", firmB.getId(), "role", "ACCOUNTANT")))), 200);
        assertThat(entries(firmA, "STAFF_ACCESS_CHANGED", mixed.getId())).isEmpty();
        Map<String, Object> inB = latest(firmB, "STAFF_ACCESS_CHANGED", mixed.getId());
        assertThat(inB.get("actor_role")).isEqualTo("OWNER");
        assertThat(changes(inB)).containsEntry("Role", Arrays.asList("Manager", "Accountant"));

        // Switching them off is in both firms' logs.
        assertStatus(call(owner, null, patch("/api/v1/people/" + mixed.getId() + "/status"), Map.of("active", false)), 200);
        assertThat(entries(firmA, "STAFF_DISABLED", mixed.getId())).hasSize(1);
        assertThat(entries(firmB, "STAFF_DISABLED", mixed.getId())).hasSize(1);
    }

    @Test
    void signIns_andWrongPasswords_areLogged() throws Exception {
        assertThat(status(login(cashier, "secret123", "10.66.0.1"))).isEqualTo(200);
        Map<String, Object> in = latest(firmA, "SIGNED_IN", cashier.getId());
        assertThat(in.get("actor_role")).isEqualTo("CASHIER");
        assertThat(in.get("area")).isEqualTo("SIGN_IN");

        // Refused, yet the attempt is kept (written apart from the sign-in that rolls back).
        assertThat(status(login(cashier, "wrong-one", "10.66.0.2"))).isEqualTo(400);
        assertThat(entries(firmA, "SIGN_IN_FAILED", cashier.getId())).hasSize(1);

        // M works in A and B: both owners' logs show it.
        assertThat(status(login(mixed, "secret123", "10.66.0.3"))).isEqualTo(200);
        assertThat(entries(firmA, "SIGNED_IN", mixed.getId())).hasSize(1);
        assertThat(entries(firmB, "SIGNED_IN", mixed.getId())).hasSize(1);
    }

    // ─────────────────────────────────────── online orders and the Munim team ──

    /**
     * Entries for actions that no longer exist still show, with a plain label made from the
     * action's name: here a bill step Munim no longer logs, in the bill's own history.
     */
    @Test
    void anEntryForAnActionThatNoLongerExists_stillShows_withAPlainLabel() throws Exception {
        long product = product(firmA, "Rice", 60, 10, null);
        long bill = dueBill(firmA, customerA.getId(), product, 1).path("id").asLong();
        jdbc.update("INSERT INTO audit_log (user_id, shop_id, actor_name, actor_role, area, action, entity_type, entity_id,"
                        + " details, changes, performed_at) VALUES (?, ?, ?, 'OWNER', 'BILLS', 'BILL_OLD_STEP_DONE', 'BILL', ?, ?, ?, now())",
                owner.getId(), firmA.getId(), owner.getName(), bill, "Old step " + run,
                "[{\"field\":\"Note\",\"from\":\"before-" + run + "\",\"to\":\"after-" + run + "\"}]");

        JsonNode e = null;
        for (JsonNode h : body(call(owner, firmA, GET("/api/v1/bills/" + bill))).path("history")) {
            if (h.path("action").asString().equals("BILL_OLD_STEP_DONE")) e = h;
        }
        assertThat(e).isNotNull();
        assertThat(e.path("label").asString()).isEqualTo("bill old step done");
        assertThat(e.path("areaLabel").asString()).isNotBlank();
        assertThat(e.path("actorName").asString()).isEqualTo(owner.getName());
        assertThat(e.path("summary").asString()).isEqualTo("Old step " + run);
        assertThat(e.path("changes").get(0).path("field").asString()).isEqualTo("Note");
        assertThat(e.path("changes").get(0).path("from").asString()).isEqualTo("before-" + run);
        assertThat(e.path("changes").get(0).path("to").asString()).isEqualTo("after-" + run);
    }

    // ──────────────────────────────────────────── nothing slips through ──

    /** Every endpoint that changes something writes an entry, or is listed here with why it doesn't. */
    private static final Map<String, String> NOT_LOGGED = Map.ofEntries(
            Map.entry("POST /api/v1/auth/logout", "signing out changes no data"),
            Map.entry("POST /api/v1/auth/set-password/check", "only checks whether a password link still works"),
            Map.entry("POST /api/v1/auth/handoff", "moves the same sign-in to another address"),
            Map.entry("POST /api/v1/auth/handoff/redeem", "the same sign-in, on the other address"),
            Map.entry("POST /api/v1/bills/parse-image", "reads a photo; saves nothing"),
            Map.entry("POST /api/v1/customers/opening-dues/read", "reads photos of the dues register; saves nothing"),
            Map.entry("POST /api/v1/imports/read", "reads a file for its preview (kept 30 minutes); saves no record"),
            Map.entry("POST /api/v1/imports/{uploadId}/preview", "the preview again with other columns; saves nothing"),
            Map.entry("POST /api/v1/voice/parse-command", "reads words; saves nothing"),
            Map.entry("POST /api/v1/voice/transcribe-and-parse", "reads audio; saves nothing"),
            Map.entry("POST /api/v1/admin/two-step/setup", "starts setting up two-step sign-in; logged when it's turned on (two-step/confirm)"),
            Map.entry("POST /api/v1/admin/two-step/verify", "a sign-in code given again; a wrong one, or a recovery code used, is logged"));

    /** The endpoints whose service writes an activity entry (checked by the tests above and by reading the code). */
    private static final Set<String> LOGGED = Set.of(
            
            
            
            
            
            "POST /api/v1/admin/two-step/confirm",
            // Munim's app releases (AppReleaseTest checks both entries).
            "POST /api/v1/auth/login", "POST /api/v1/auth/set-password", "POST /api/v1/auth/change-password",
            "PUT /api/v1/auth/profile",
            "POST /api/v1/bills", "PUT /api/v1/bills/{id}", "POST /api/v1/bills/{id}/returns", "DELETE /api/v1/bills/{id}",
            "PATCH /api/v1/bills/{id}/cancel", "POST /api/v1/bills/{id}/payments", "POST /api/v1/bills/{id}/whatsapp/send",
            // From the firm's own WhatsApp number (WhatsAppSendingTest checks each entry).
            "POST /api/v1/bills/{id}/whatsapp/deliver",
            "POST /api/v1/whatsapp/connect", "POST /api/v1/whatsapp/connect-test", "DELETE /api/v1/whatsapp/connection",
            "PUT /api/v1/whatsapp/settings", "POST /api/v1/whatsapp/template",
            
            
            "POST /api/v1/categories", "PUT /api/v1/categories/{id}", "DELETE /api/v1/categories/{id}",
            "POST /api/v1/customers", "PUT /api/v1/customers/{id}",
            "POST /api/v1/customers/{id}/payments", "POST /api/v1/customers/opening-dues",
            "POST /api/v1/customers/{id}/opening-dues", "POST /api/v1/auth/signup",
            "PUT /api/v1/customers/{id}/opening-dues/{dueId}", "DELETE /api/v1/customers/{id}/opening-dues/{dueId}",
            // WhatsApp (Meta), not a person: a customer's agreement or STOP is logged as theirs, a failed
            // delivery and news about the number or template as "WhatsApp". Statuses that only move a bill's
            // message on (sent, delivered, read) change no record of the firm's, so they add no entry.
            "POST /api/v1/public/whatsapp/webhook",
            "POST /api/v1/inventory/transfer", "POST /api/v1/inventory/adjust",
            "POST /api/v1/media/avatar", "DELETE /api/v1/media/avatar", "POST /api/v1/media/shop-logo",
            "DELETE /api/v1/media/shop-logo",
            "POST /api/v1/people", "PUT /api/v1/people/{id}/firms", "PATCH /api/v1/people/{id}/status",
            "PATCH /api/v1/people/{id}/password", "DELETE /api/v1/people/{id}", "DELETE /api/v1/people/{id}/avatar",
            // The owner's own staff roles (16 Nov 2026): STAFF_ROLE_ADDED, _CHANGED and _REMOVED in each of their firms.
            "POST /api/v1/people/roles", "PUT /api/v1/people/roles/{roleId}", "DELETE /api/v1/people/roles/{roleId}",
            // A list's own columns (16 Nov 2026): the page's *_COLUMNS_CHANGED; a bill's own values: BILL_EDITED.
            "PUT /api/v1/columns/{page}", "PATCH /api/v1/bills/{id}/columns",
            
            "POST /api/v1/products", "PUT /api/v1/products/{id}",
            // "Also sold as piece" (19 Nov 2026): PRODUCT_EDITED, and each godown's stock as an adjustment.
            "POST /api/v1/products/{id}/open-box",
            "DELETE /api/v1/products/{id}", "POST /api/v1/products/{id}/suppliers",
            "DELETE /api/v1/products/{id}/suppliers/{supplierId}",
            "POST /api/v1/purchase-plans", "POST /api/v1/purchase-plans/bulk", "PUT /api/v1/purchase-plans/{id}",
            "DELETE /api/v1/purchase-plans/{id}",
            "PUT /api/v1/shop",
            "POST /api/v1/purchases", "PATCH /api/v1/purchases/{id}/cancel",
            "POST /api/v1/warehouses", "PUT /api/v1/warehouses/{id}", "PATCH /api/v1/warehouses/{id}/default",
            "PATCH /api/v1/warehouses/{id}/active",
            "POST /api/v1/suppliers", "PUT /api/v1/suppliers/{id}",
            "POST /api/v1/suppliers/{id}/payments", "DELETE /api/v1/suppliers/{id}",
            // The universal import's start: the import buttons' savers, with their entries (UniversalImportTest).
            "POST /api/v1/imports/{uploadId}/start");

    @Test
    void everyEndpointThatChangesSomething_isLoggedOrSaysWhyNot() {
        Set<String> found = new TreeSet<>();
        for (RequestMappingInfo info : mappings.getHandlerMethods().keySet()) {
            for (RequestMethod method : info.getMethodsCondition().getMethods()) {
                if (method == RequestMethod.GET || method == RequestMethod.HEAD || method == RequestMethod.OPTIONS) continue;
                for (String path : info.getPatternValues()) found.add(method + " " + path);
            }
        }
        Set<String> unknown = new TreeSet<>(found);
        unknown.removeAll(LOGGED);
        unknown.removeAll(NOT_LOGGED.keySet());
        assertThat(unknown).as("new endpoints that change data: log them (ActivityService) or add them to NOT_LOGGED")
                .isEmpty();
        Set<String> stale = new TreeSet<>(LOGGED);
        stale.removeAll(found);
        assertThat(stale).as("listed but no longer an endpoint").isEmpty();
    }
}
