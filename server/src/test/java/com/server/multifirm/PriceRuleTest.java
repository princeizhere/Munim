package com.server.multifirm;

import tools.jackson.databind.JsonNode;
import com.server.dto.bill.UpdateBillRequest;
import com.server.exception.ForbiddenException;
import com.server.model.FirmRole;
import com.server.model.User;
import com.server.service.BillService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MvcResult;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.*;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

/**
 * The owner's price rule (decided 27 Oct 2026): only the Owner and a Manager change the price of
 * an item, in the catalogue (PRODUCTS_MANAGE) or on a bill (BILLING_PRICE_CHANGE). No other role
 * prices anything:
 * <ul>
 *   <li>an item that isn't in the catalogue (a custom line) has no selling price, so billing one
 *       is the Owner's and a Manager's alone, on a new bill and on an edit (keeping one that's
 *       already on the bill unchanged is fine);</li>
 *   <li>a product's prices, like everything else about it, are the Owner's and a Manager's to
 *       change (the Manager has the Owner's catalogue rights, decided the same day), logged with
 *       before and after;</li>
 *   <li>a purchase's cost is the supplier's price for that purchase: it never changes a
 *       product's catalogue prices.</li>
 * </ul>
 * Firm A: owner O, and a Manager, Cashier, Accountant and Inventory Manager.
 */
class PriceRuleTest extends VerifyFixtures {

    private static final String CUSTOM_REFUSED =
            "Only the Owner or a Manager can bill an item that isn't in the catalogue. Add it to the catalogue first.";

    @Autowired private BillService billService;

    private User manager, accountant, inventory;

    @BeforeEach
    void staff() {
        manager = staff(FirmRole.MANAGER);
        accountant = staff(FirmRole.ACCOUNTANT);
        inventory = staff(FirmRole.INVENTORY_MANAGER);
    }

    // ───────────────────────────────────────────────────────────── helpers ──

    private User staff(FirmRole role) {
        User u = user(role.name().toLowerCase(Locale.ROOT), role.toRole(), owner);
        member(firmA, u, role);
        return u;
    }

    /** Everyone in firm A who may not change prices. */
    private List<User> others() {
        return List.of(cashier, accountant, inventory);
    }

    private static Map<String, Object> custom(String name, int qty, int price) {
        return Map.of("customName", name, "quantity", qty, "unitPrice", price);
    }

    private static Map<String, Object> line(long productId, int qty) {
        return Map.of("productId", productId, "quantity", qty);
    }

    /** A bill on credit for customer A. */
    private MvcResult bill(User who, List<Map<String, Object>> items) throws Exception {
        return call(who, firmA, post("/api/v1/bills"), Map.of("customerId", customerA.getId(), "items", items, "paidAmount", 0));
    }

    private long bills() {
        return jdbc.queryForObject("SELECT count(*) FROM bills WHERE shop_id = ?", Long.class, firmA.getId());
    }

    private BigDecimal stockOf(long productId) {
        return jdbc.queryForObject("SELECT stock_quantity FROM products WHERE id = ?", BigDecimal.class, productId);
    }

    private Map<String, Object> productRow(long productId) {
        return jdbc.queryForMap("SELECT name, unit, selling_price, wholesale_price, cost_price, is_active"
                + " FROM products WHERE id = ?", productId);
    }

    private BigDecimal price(long productId, String column) {
        return jdbc.queryForObject("SELECT " + column + " FROM products WHERE id = ?", BigDecimal.class, productId);
    }

    private long entries(String action, long productId) {
        return jdbc.queryForObject("SELECT count(*) FROM audit_log WHERE shop_id = ? AND action = ? AND entity_id = ?",
                Long.class, firmA.getId(), action, productId);
    }

    private String nameOf(long productId) {
        return jdbc.queryForObject("SELECT name FROM products WHERE id = ?", String.class, productId);
    }

    /** The bill's lines as "name qty x price", in order. */
    private List<String> lines(long billId) {
        return jdbc.queryForList("SELECT product_name || ' ' || trim_scale(quantity) || ' x ' || trim_scale(unit_price) FROM bill_items"
                + " WHERE bill_id = ? ORDER BY id", String.class, billId);
    }

    private UpdateBillRequest edit(List<Map<String, Object>> items) {
        return json.convertValue(Map.of("customerId", customerA.getId(), "items", items), UpdateBillRequest.class);
    }

    // ─────────────────────────────────────────── custom lines on a bill ──

    @Test
    void anItemNotInTheCatalogue_onANewBill_isTheOwnersAndAManagersAlone() throws Exception {
        long rice = product(firmA, "Rice", 50, 20, null);
        long billsBefore = bills();
        BigDecimal dueBefore = customerDue(customerA.getId());
        BigDecimal stockBefore = stockOf(rice);

        // The Cashier bills, so is told why; the others can't bill at all.
        MvcResult cashiers = bill(cashier, List.of(line(rice, 1), custom("Loose jaggery", 2, 45)));
        assertStatus(cashiers, 403);
        assertThat(body(cashiers).path("error").asString()).isEqualTo(CUSTOM_REFUSED);
        for (User u : others()) {
            assertThat(bill(u, List.of(custom("Loose jaggery", 2, 45))).getResponse().getStatus())
                    .as(u.getName()).isEqualTo(403);
        }
        // Nothing was billed, owed or taken out of stock.
        assertThat(bills()).isEqualTo(billsBefore);
        assertThat(customerDue(customerA.getId())).isEqualByComparingTo(dueBefore);
        assertThat(stockOf(rice)).isEqualByComparingTo(stockBefore);

        for (User u : List.of(owner, manager)) {
            MvcResult r = bill(u, List.of(line(rice, 1), custom("Loose jaggery", 2, 45)));
            assertStatus(r, 201);
            assertThat(lines(body(r).path("id").asLong())).as(u.getName()).contains("Loose jaggery 2 x 45");
        }
    }

    @Test
    void anItemNotInTheCatalogue_onABillEdit_mayOnlyStayAsItWas() throws Exception {
        // A new firm's default is its Shop (4 Nov 2026), whose lines load with the bill and so keep their
        // rows: here the default is a godown, so the lines aren't loaded and can be written in the edit's order.
        assertStatus(call(owner, firmA, post("/api/v1/warehouses"), java.util.Map.of("name", "Main " + run + " " + seq(), "makeDefault", true)), 201);
        long rice = product(firmA, "Rice", 50, 20, null);
        JsonNode made = body(bill(owner, List.of(line(rice, 1), custom("Loose jaggery", 2, 45), custom("Sack", 1, 10))));
        long id = made.path("id").asLong();
        List<String> before = lines(id);
        BigDecimal dueBefore = customerDue(customerA.getId());

        // Through the API, editing needs BILLS_MANAGE and BILLING_CREATE: none of the others may.
        Map<String, Object> repriced = Map.of("customerId", customerA.getId(),
                "items", List.of(line(rice, 1), custom("Loose jaggery", 2, 40), custom("Sack", 1, 10)));
        for (User u : others()) {
            assertThat(call(u, firmA, put("/api/v1/bills/" + id), repriced).getResponse().getStatus())
                    .as(u.getName()).isEqualTo(403);
        }
        assertThat(lines(id)).isEqualTo(before);

        // The service's own rule (for anyone who may edit but not set prices): changing, renaming,
        // adding or repeating a custom line is refused, and the bill stays as it was.
        long cashierId = cashier.getId();
        List<List<Map<String, Object>>> refused = List.of(
                List.of(line(rice, 1), custom("Loose jaggery", 2, 40), custom("Sack", 1, 10)),
                List.of(line(rice, 1), custom("Loose jaggery", 3, 45), custom("Sack", 1, 10)),
                List.of(line(rice, 1), custom("Jaggery", 2, 45), custom("Sack", 1, 10)),
                List.of(line(rice, 1), custom("Loose jaggery", 2, 45), custom("Sack", 1, 10), custom("Rope", 1, 20)),
                List.of(line(rice, 1), custom("Loose jaggery", 2, 45), custom("Sack", 1, 10), custom("Sack", 1, 10)));
        for (List<Map<String, Object>> items : refused) {
            assertThatThrownBy(() -> billService.update(firmA.getId(), cashierId, id, edit(items), false))
                    .as(items.toString()).isInstanceOf(ForbiddenException.class).hasMessage(CUSTOM_REFUSED);
        }
        assertThat(lines(id)).isEqualTo(before);
        assertThat(customerDue(customerA.getId())).isEqualByComparingTo(dueBefore);

        // Kept as they were (in any order), with a catalogue line changed: allowed.
        billService.update(firmA.getId(), cashierId, id,
                edit(List.of(custom("Sack", 1, 10), line(rice, 2), custom("Loose jaggery", 2, 45))), false);
        assertThat(lines(id)).containsExactly("Sack 1 x 10", nameOf(rice) + " 2 x 50", "Loose jaggery 2 x 45");

        // A Manager changes a custom line's price.
        MvcResult r = call(manager, firmA, put("/api/v1/bills/" + id), repriced);
        assertStatus(r, 200);
        assertThat(lines(id)).contains("Loose jaggery 2 x 40");
    }

    // ───────────────────────────────────────── a product's catalogue prices ──

    @Test
    void aProductsPrices_areTheOwnersAndAManagers_andNobodyElses() throws Exception {
        long oil = product(firmA, "Oil", 150, 5, null);
        String name = nameOf(oil);
        Map<String, Object> rowBefore = productRow(oil);
        long editsBefore = entries("PRODUCT_EDITED", oil);
        long productsBefore = jdbc.queryForObject("SELECT count(*) FROM products WHERE shop_id = ?", Long.class, firmA.getId());
        MockMultipartFile csv = new MockMultipartFile("file", "products.csv", "text/csv",
                ("name,price\nDal " + run + ",80\n").getBytes(StandardCharsets.UTF_8));

        for (User u : others()) {
            // An edit (prices included), adding one (as Purchases' Add New Product does), deleting, an import.
            assertThat(call(u, firmA, put("/api/v1/products/" + oil), Map.of("name", name, "sellingPrice", 99, "costPrice", 80))
                    .getResponse().getStatus()).as(u.getName() + " edit").isEqualTo(403);
            assertThat(call(u, firmA, post("/api/v1/products"), Map.of("name", "New " + run, "sellingPrice", 99))
                    .getResponse().getStatus()).as(u.getName() + " add").isEqualTo(403);
            assertThat(call(u, firmA, delete("/api/v1/products/" + oil)).getResponse().getStatus())
                    .as(u.getName() + " delete").isEqualTo(403);
            MvcResult imported = listImport(u, firmA, "products", csv.getOriginalFilename(), "text/csv", csv.getBytes(), null);
            assertThat(imported.getResponse().getStatus()).as(u.getName() + " import").isEqualTo(403);
        }
        assertThat(productRow(oil)).isEqualTo(rowBefore);
        assertThat(entries("PRODUCT_EDITED", oil)).isEqualTo(editsBefore);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM products WHERE shop_id = ?", Long.class, firmA.getId()))
                .isEqualTo(productsBefore);

        // The Manager changes the prices with the normal edit, and it's logged as theirs.
        MvcResult r = call(manager, firmA, put("/api/v1/products/" + oil), Map.of("name", name, "sellingPrice", 160, "costPrice", 125));
        assertStatus(r, 200);
        assertThat(price(oil, "selling_price")).isEqualByComparingTo("160");
        assertThat(price(oil, "cost_price")).isEqualByComparingTo("125");
        assertThat(jdbc.queryForObject("SELECT changed_by FROM price_history WHERE product_id = ? ORDER BY id DESC LIMIT 1",
                Long.class, oil)).isEqualTo(manager.getId());
        JsonNode h = body(call(cashier, firmA, GET("/api/v1/products/" + oil + "/history")));
        assertThat(h.path("changedByName").asString()).isEqualTo(manager.getName());
        JsonNode last = h.path("history").get(h.path("history").size() - 1);
        assertThat(last.path("actorRole").asString()).isEqualTo("MANAGER");
        Map<String, List<String>> changes = new LinkedHashMap<>();
        for (JsonNode c : last.path("changes")) {
            changes.put(c.path("field").asString(), Arrays.asList(
                    c.path("from").isNull() ? null : c.path("from").asString(), c.path("to").asString()));
        }
        assertThat(changes).containsExactly(
                Map.entry("Selling price", Arrays.asList("Rs 150", "Rs 160")),
                Map.entry("Cost price", Arrays.asList(null, "Rs 125")));

        // The Owner too.
        assertStatus(call(owner, firmA, put("/api/v1/products/" + oil), Map.of("name", name, "sellingPrice", 165)), 200);
        assertThat(price(oil, "selling_price")).isEqualByComparingTo("165");
    }

    // ─────────────────────────────────────────── purchases keep their cost ──

    @Test
    void aPurchase_neverChangesACataloguePrice() throws Exception {
        long oil = product(firmA, "Oil", 150, 5, null);
        assertStatus(call(owner, firmA, put("/api/v1/products/" + oil),
                Map.of("name", nameOf(oil), "sellingPrice", 150, "costPrice", 120, "mrp", 180)), 200); // its MRP: a bill's products need one
        long supplier = supplier(firmA, "Oil Co");
        long edits = entries("PRODUCT_EDITED", oil);

        // The Inventory Manager records a purchase at the supplier's price for it.
        MvcResult r = call(inventory, firmA, post("/api/v1/purchases"), Map.of("supplierId", supplier,
                "items", List.of(Map.of("productId", oil, "quantity", 2, "costPrice", 99)), "paidAmount", 0));
        assertThat(r.getResponse().getStatus()).as(r.getResponse().getContentAsString()).isIn(200, 201);

        assertThat(price(oil, "selling_price")).isEqualByComparingTo("150");
        assertThat(price(oil, "cost_price")).isEqualByComparingTo("120");
        assertThat(entries("PRODUCT_EDITED", oil)).isEqualTo(edits);
    }
}
