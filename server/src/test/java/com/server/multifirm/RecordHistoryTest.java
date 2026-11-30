package com.server.multifirm;

import tools.jackson.databind.JsonNode;
import com.server.model.FirmRole;
import com.server.model.Shop;
import com.server.model.User;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MvcResult;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.*;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

/**
 * Who did what, shown on products, customers, suppliers and staff (27 Oct 2026): each record says
 * who added it and who changed it last, with every change, to whoever may see that record. A
 * firm's record shows only that firm's entries; a staff member's, only their owner's firms. A
 * record an import added says who imported it, and from what.
 * <p>
 * Firm A: owner O, cashier S. M is a Cashier in A and a Manager in B. Firm C is another owner's.
 */
class RecordHistoryTest extends VerifyFixtures {

    // ───────────────────────────────────────────────────────────── helpers ──

    private static int status(MvcResult r) {
        return r.getResponse().getStatus();
    }

    /** A member of {@code firm} with {@code role}, made for this test. */
    private User staff(Shop firm, FirmRole role) {
        User u = user(role.name().toLowerCase(Locale.ROOT), role.toRole(), owner);
        member(firm, u, role);
        return u;
    }

    /** An entry about the record written straight into {@code firm}'s log, as if someone there did it now. */
    private void plant(Shop firm, String area, String action, String type, long id) {
        jdbc.update("INSERT INTO audit_log (shop_id, actor_name, actor_role, area, action, entity_type, entity_id, details, performed_at)"
                + " VALUES (?, 'Intruder', 'OWNER', ?, ?, ?, ?, 'planted', now() + interval '1 minute')", firm.getId(), area, action, type, id);
    }

    /** "actor label" for each step, oldest first. */
    private static List<String> steps(JsonNode h) {
        List<String> out = new ArrayList<>();
        for (JsonNode e : h.path("history")) out.add(e.path("actorName").asString() + " " + e.path("label").asString());
        return out;
    }

    /** One step's changes, as field → [from, to]. */
    private static Map<String, List<String>> changes(JsonNode step) {
        Map<String, List<String>> out = new LinkedHashMap<>();
        for (JsonNode c : step.path("changes")) {
            out.put(c.path("field").asString(), Arrays.asList(
                    c.path("from").isNull() ? null : c.path("from").asString(),
                    c.path("to").isNull() ? null : c.path("to").asString()));
        }
        return out;
    }

    private static List<String> firms(JsonNode step) {
        return Arrays.asList(step.path("shopName").asString().split(", "));
    }

    // ──────────────────────────────────────────────────────────── products ──

    @Test
    void aProduct_saysWhoAddedAndChangedIt_toAnyoneWhoMaySeeProducts() throws Exception {
        long product = product(firmA, "Oil", 150, 5, null);
        String name = jdbc.queryForObject("SELECT name FROM products WHERE id = ?", String.class, product);
        assertStatus(call(owner, firmA, put("/api/v1/products/" + product), Map.of("name", name, "sellingPrice", 155)), 200);
        long supplier = supplier(firmA, "Oil Co");
        assertStatus(call(owner, firmA, post("/api/v1/products/" + product + "/suppliers"),
                Map.of("supplierIds", List.of(supplier))), 200);
        // A stock move is shown on Inventory, not with the product's changes.
        assertStatus(call(owner, firmA, post("/api/v1/inventory/adjust"),
                Map.of("productId", product, "quantityChange", -1, "reason", "damaged")), 200);
        // Someone in another firm's log, about the same id, newest of all: never shown here.
        plant(firmC, "PRODUCTS", "PRODUCT_EDITED", "PRODUCT", product);

        // The cashier may see products, so sees all of it.
        JsonNode h = body(call(cashier, firmA, GET("/api/v1/products/" + product + "/history")));
        assertThat(h.path("addedByName").asString()).isEqualTo(owner.getName());
        assertThat(h.path("addedFrom").isNull()).as("added by hand, not imported").isTrue();
        assertThat(h.path("changedByName").asString()).isEqualTo(owner.getName());
        assertThat(h.path("addedAt").asString()).isNotBlank();
        assertThat(h.path("changedAt").asString()).isNotBlank();
        assertThat(steps(h)).containsExactly(
                owner.getName() + " added a product",
                owner.getName() + " edited a product",
                owner.getName() + " linked a supplier to a product");
        JsonNode edit = h.path("history").get(1);
        assertThat(edit.path("actorRole").asString()).isEqualTo("OWNER");
        assertThat(changes(edit)).containsExactly(Map.entry("Selling price", Arrays.asList("Rs 150", "Rs 155")));
        assertThat(changes(h.path("history").get(0))).containsEntry("Selling price", Arrays.asList(null, "Rs 150"));
        // A firm's own record names no firm.
        assertThat(edit.path("shopName").isNull()).isTrue();

        // Not someone who can't see products (an Accountant), nor from another firm.
        assertThat(status(call(staff(firmA, FirmRole.ACCOUNTANT), firmA, GET("/api/v1/products/" + product + "/history")))).isEqualTo(403);
        assertThat(status(call(owner, firmB, GET("/api/v1/products/" + product + "/history")))).isEqualTo(404);
        assertThat(status(call(otherOwner, firmC, GET("/api/v1/products/" + product + "/history")))).isEqualTo(404);
    }

    // ─────────────────────────────────────────────────────────── customers ──

    @Test
    void aCustomer_saysWhoAddedAndChangedThem_andLeavesPaymentsToTheirList() throws Exception {
        // The owner adds a customer in B; M (Manager in B) moves them to another city.
        MvcResult made = call(owner, firmB, post("/api/v1/customers"), Map.of("name", "Ram Traders " + run, "city", "Indore"));
        assertThat(status(made)).isIn(200, 201);
        long customer = body(made).path("id").asLong();
        assertStatus(call(mixed, firmB, put("/api/v1/customers/" + customer),
                Map.of("name", "Ram Traders " + run, "city", "Ujjain")), 200);
        // A payment from them is in their payments list, not their changes.
        dueBill(firmB, customer, product(firmB, "Atta", 400, 10, null), 1);
        assertStatus(call(owner, firmB, post("/api/v1/customers/" + customer + "/payments"),
                Map.of("amount", 100, "paymentMode", "CASH")), 200);
        plant(firmA, "CUSTOMERS", "CUSTOMER_EDITED", "CUSTOMER", customer);

        JsonNode h = body(call(mixed, firmB, GET("/api/v1/customers/" + customer + "/history")));
        assertThat(h.path("addedByName").asString()).isEqualTo(owner.getName());
        assertThat(h.path("changedByName").asString()).isEqualTo(mixed.getName());
        assertThat(steps(h)).containsExactly(
                owner.getName() + " added a customer",
                mixed.getName() + " edited a customer");
        JsonNode edit = h.path("history").get(1);
        assertThat(edit.path("actorRole").asString()).isEqualTo("MANAGER");
        assertThat(changes(edit)).containsExactly(Map.entry("City", Arrays.asList("Indore", "Ujjain")));

        // A customer the log has nothing for (added before it began): their own date, nobody named.
        JsonNode old = body(call(cashier, firmA, GET("/api/v1/customers/" + customerA.getId() + "/history")));
        assertThat(old.path("addedByName").isNull()).isTrue();
        assertThat(old.path("addedAt").asString()).isNotBlank();
        assertThat(old.path("changedByName").isNull()).isTrue();
        assertThat(old.path("history")).isEmpty();

        // Not someone who can't see customers (an Inventory Manager), nor from another firm.
        assertThat(status(call(staff(firmB, FirmRole.INVENTORY_MANAGER), firmB, GET("/api/v1/customers/" + customer + "/history"))))
                .isEqualTo(403);
        assertThat(status(call(owner, firmA, GET("/api/v1/customers/" + customer + "/history")))).isEqualTo(404);
    }

    // ─────────────────────────────────────────────────────────── suppliers ──

    @Test
    void aSupplier_saysWhoAddedAndChangedThem_toAnyoneWhoMaySeeSuppliers() throws Exception {
        long supplier = supplier(firmA, "Salt Co");
        String name = jdbc.queryForObject("SELECT name FROM suppliers WHERE id = ?", String.class, supplier);
        assertStatus(call(owner, firmA, put("/api/v1/suppliers/" + supplier), Map.of("name", name, "company", "Tata")), 200);
        // A payment to them is in their payments list, not their changes.
        duePurchase(firmA, supplier, product(firmA, "Salt", 20, 10, null), 5, 15);
        assertStatus(call(owner, firmA, post("/api/v1/suppliers/" + supplier + "/payments"),
                Map.of("amount", 30, "paymentMode", "CASH")), 200);
        plant(firmB, "SUPPLIERS", "SUPPLIER_EDITED", "SUPPLIER", supplier);

        JsonNode h = body(call(staff(firmA, FirmRole.INVENTORY_MANAGER), firmA, GET("/api/v1/suppliers/" + supplier + "/history")));
        assertThat(h.path("addedByName").asString()).isEqualTo(owner.getName());
        assertThat(h.path("changedByName").asString()).isEqualTo(owner.getName());
        assertThat(steps(h)).containsExactly(
                owner.getName() + " added a supplier",
                owner.getName() + " edited a supplier");
        assertThat(changes(h.path("history").get(1))).containsExactly(Map.entry("Company", Arrays.asList(null, "Tata")));

        // Not the cashier (no suppliers), nor from another firm.
        assertThat(status(call(cashier, firmA, GET("/api/v1/suppliers/" + supplier + "/history")))).isEqualTo(403);
        assertThat(status(call(owner, firmB, GET("/api/v1/suppliers/" + supplier + "/history")))).isEqualTo(404);
    }

    // ───────────────────────────────────────────────────────────── imports ──

    /** The page's import button: {@code list} is "customers", "suppliers" or "products". */
    private JsonNode importFile(User u, Shop firm, String list, String name, byte[] bytes) throws Exception {
        MvcResult r = listImport(u, firm, list, name, "application/octet-stream", bytes, null);
        assertStatus(r, 201);
        return body(r);
    }

    /** The history of the record called {@code name} in {@code firm}'s {@code list} ("customers" …), as the owner sees it. */
    private JsonNode historyOf(Shop firm, String list, String name) throws Exception {
        long id = jdbc.queryForObject("SELECT id FROM " + list + " WHERE shop_id = ? AND name = ?", Long.class, firm.getId(), name);
        return body(call(owner, firm, GET("/api/v1/" + list + "/" + id + "/history")));
    }

    /** Added by {@code who}, from {@code from}: one step, saying only where it came from. */
    private static void addedByImport(JsonNode h, User who, String label, String from) {
        assertThat(h.path("addedByName").asString()).isEqualTo(who.getName());
        assertThat(h.path("addedAt").asString()).isNotBlank();
        assertThat(h.path("addedFrom").asString()).isEqualTo(from);
        assertThat(steps(h)).containsExactly(who.getName() + " " + label);
        assertThat(changes(h.path("history").get(0))).containsExactly(Map.entry("From", Arrays.asList(null, from)));
    }

    /** A text PDF whose rows' cells stand apart, as a list printed from accounts software does. */
    private static byte[] pdfColumns(String[]... rows) throws Exception {
        try (PDDocument doc = new PDDocument(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            PDPage page = new PDPage();
            doc.addPage(page);
            try (PDPageContentStream cs = new PDPageContentStream(doc, page)) {
                cs.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 11);
                float y = 720;
                for (String[] row : rows) {
                    for (int i = 0; i < row.length; i++) {
                        cs.beginText();
                        cs.newLineAtOffset(50 + i * 160, y);
                        cs.showText(row[i]);
                        cs.endText();
                    }
                    y -= 18;
                }
            }
            doc.save(out);
            return out.toByteArray();
        }
    }

    private static byte[] pdf(String... lines) throws Exception {
        try (PDDocument doc = new PDDocument(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            PDPage page = new PDPage();
            doc.addPage(page);
            try (PDPageContentStream cs = new PDPageContentStream(doc, page)) {
                cs.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 11);
                float y = 720;
                for (String line : lines) {
                    cs.beginText();
                    cs.newLineAtOffset(50, y);
                    cs.showText(line);
                    cs.endText();
                    y -= 18;
                }
            }
            doc.save(out);
            return out.toByteArray();
        }
    }

    @Test
    void importedRecords_sayWhoImportedThem_andFromWhat() throws Exception {
        // A Tally master file on each page of firm B: M (a Manager there) imports the customers, the owner the rest.
        byte[] tally;
        try (InputStream in = RecordHistoryTest.class.getResourceAsStream("/imports/tally-masters.xml")) {
            tally = in.readAllBytes();
        }
        assertThat(importFile(mixed, firmB, "customers", "Master.xml", tally).path("imported").asInt()).isEqualTo(4);
        assertThat(importFile(owner, firmB, "suppliers", "Master.xml", tally).path("imported").asInt()).isEqualTo(1);
        assertThat(importFile(owner, firmB, "products", "Master.xml", tally).path("imported").asInt()).isEqualTo(4);

        JsonNode customer = historyOf(firmB, "customers", "Sharma Kirana Store");
        addedByImport(customer, mixed, "added a customer", "a Tally XML import");
        assertThat(customer.path("history").get(0).path("actorRole").asString()).isEqualTo("MANAGER");
        addedByImport(historyOf(firmB, "suppliers", "Mahesh Salt Co"), owner, "added a supplier", "a Tally XML import");
        addedByImport(historyOf(firmB, "products", "Aashirvaad Atta 10kg"), owner, "added a product", "a Tally XML import");

        // One entry for each record added, and still one for each file.
        Map<String, Integer> added = Map.of("CUSTOMER", 4, "SUPPLIER", 1, "PRODUCT", 4);
        added.forEach((type, n) -> {
            assertThat(jdbc.queryForObject("SELECT COUNT(DISTINCT entity_id) FROM audit_log WHERE shop_id = ? AND action = ?",
                    Integer.class, firmB.getId(), type + "_CREATED")).as(type).isEqualTo(n);
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM audit_log WHERE shop_id = ? AND action = ? AND entity_id IS NULL",
                    Integer.class, firmB.getId(), type + "S_IMPORTED")).as(type + " file").isEqualTo(1);
        });

        // The import buttons with no preview: customers and products from a CSV, suppliers from a PDF.
        importFile(owner, firmA, "customers", "customers.csv",
                ("name,phone,city\nOld Way " + run + ",9000000001,Indore\n").getBytes(StandardCharsets.UTF_8));
        addedByImport(historyOf(firmA, "customers", "Old Way " + run), owner, "added a customer", "a CSV import");
        importFile(owner, firmA, "products", "items.csv", ("name,quantity,mrp,sale price\nOld Item " + run + ",12,20,18\n").getBytes(StandardCharsets.UTF_8));
        addedByImport(historyOf(firmA, "products", "Old Item " + run), owner, "added a product", "a CSV import");
        importFile(owner, firmA, "suppliers", "creditors.pdf",
                pdfColumns(new String[]{"S.No", "Supplier Name", "Mobile"}, new String[]{"1", "Ganesh " + run + " Traders", "9876500000"}));
        addedByImport(historyOf(firmA, "suppliers", "Ganesh " + run + " Traders"), owner, "added a supplier", "a PDF import");
    }

    @Test
    void anImportedRecordThatIsntSaved_hasNoEntry_andOneWhoseEntryIsRefused_isntSaved() throws Exception {
        // Named for this run: another test run may share the database.
        String refuse = "history_refuse_" + run, unlog = "history_unlog_" + run;
        jdbc.execute("CREATE OR REPLACE FUNCTION " + refuse + "() RETURNS trigger AS 'BEGIN "
                + "IF NEW.name = ''Refuse me " + run + "'' THEN RAISE EXCEPTION ''refused by the test''; END IF; RETURN NEW; END' LANGUAGE plpgsql");
        jdbc.execute("CREATE TRIGGER " + refuse + " AFTER INSERT ON customers FOR EACH ROW EXECUTE FUNCTION " + refuse + "()");
        jdbc.execute("CREATE OR REPLACE FUNCTION " + unlog + "() RETURNS trigger AS 'BEGIN "
                + "IF NEW.details = ''Unloggable " + run + "'' THEN RAISE EXCEPTION ''entry refused by the test''; END IF; RETURN NEW; END' LANGUAGE plpgsql");
        jdbc.execute("CREATE TRIGGER " + unlog + " BEFORE INSERT ON audit_log FOR EACH ROW EXECUTE FUNCTION " + unlog + "()");
        try {
            StringBuilder csv = new StringBuilder("Account Name,Op. Bal.,Dr/Cr\n");
            for (String n : List.of("Good One", "Refuse me", "Unloggable", "Good Two")) csv.append(n).append(' ').append(run).append(",100,Dr\n");
            JsonNode result = importFile(owner, firmA, "customers", "accounts.csv", csv.toString().getBytes(StandardCharsets.UTF_8));
            assertThat(result.path("imported").asInt()).isEqualTo(2);
            assertThat(result.path("errors").toString()).contains("Refuse me " + run, "Unloggable " + run);
        } finally {
            jdbc.execute("DROP TRIGGER IF EXISTS " + refuse + " ON customers");
            jdbc.execute("DROP FUNCTION IF EXISTS " + refuse + "()");
            jdbc.execute("DROP TRIGGER IF EXISTS " + unlog + " ON audit_log");
            jdbc.execute("DROP FUNCTION IF EXISTS " + unlog + "()");
        }

        // The two saved say who added them; the other two are neither saved nor logged as added.
        for (String n : List.of("Good One ", "Good Two ")) {
            addedByImport(historyOf(firmA, "customers", n + run), owner, "added a customer", "a CSV import");
        }
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM customers WHERE shop_id = ? AND name IN (?, ?)",
                Integer.class, firmA.getId(), "Refuse me " + run, "Unloggable " + run)).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM audit_log WHERE shop_id = ? AND action = 'CUSTOMER_CREATED'",
                Integer.class, firmA.getId())).isEqualTo(2);
    }

    // ─────────────────────────────────────────────────────────────── staff ──

    @Test
    void aStaffMember_showsWhatHappenedInTheirOwnersFirms_eachStepOnce() throws Exception {
        // Added to A and B as a Cashier: logged in each firm, shown once naming both.
        MvcResult made = call(owner, null, post("/api/v1/people"), Map.of("name", "Imran " + run,
                "email", "imran-" + run + "@test.local", "password", "secret123",
                "firms", List.of(Map.of("shopId", firmA.getId(), "role", "CASHIER"), Map.of("shopId", firmB.getId(), "role", "CASHIER"))));
        assertStatus(made, 201);
        long id = body(made).path("id").asLong();
        User person = users.findById(id).orElseThrow();
        // Made a Manager in B only: one step, in B.
        assertStatus(call(owner, null, put("/api/v1/people/" + id + "/firms"), Map.of("firms", List.of(
                Map.of("shopId", firmA.getId(), "role", "CASHIER"), Map.of("shopId", firmB.getId(), "role", "MANAGER")))), 200);
        // Their own new phone number: logged in both firms, with a different role in each.
        assertStatus(call(person, null, put("/api/v1/auth/profile"),
                Map.of("name", person.getName(), "email", person.getEmail(), "phone", "9876543210",
                        "currentPassword", "secret123")), 200);
        // Switched off: logged in both firms.
        assertStatus(call(owner, null, patch("/api/v1/people/" + id + "/status"), Map.of("active", false)), 200);
        // Signing in isn't a change to them; another owner's firm (C) never shows.
        jdbc.update("INSERT INTO audit_log (shop_id, actor_name, area, action, entity_type, entity_id, performed_at)"
                + " VALUES (?, 'x', 'SIGN_IN', 'SIGNED_IN', 'USER', ?, now())", firmA.getId(), id);
        plant(firmC, "STAFF", "STAFF_ENABLED", "USER", id);

        JsonNode h = body(call(owner, null, GET("/api/v1/people/" + id + "/history")));
        assertThat(h.path("addedByName").asString()).isEqualTo(owner.getName());
        assertThat(h.path("changedByName").asString()).isEqualTo(owner.getName());
        assertThat(steps(h)).containsExactly(
                owner.getName() + " added a staff member",
                owner.getName() + " changed a staff member's access",
                person.getName() + " changed their profile",
                owner.getName() + " disabled a staff member");
        JsonNode[] s = new JsonNode[4];
        for (int i = 0; i < 4; i++) s[i] = h.path("history").get(i);
        assertThat(firms(s[0])).containsExactlyInAnyOrder(firmA.getName(), firmB.getName());
        assertThat(changes(s[0])).containsEntry("Role", Arrays.asList(null, "Cashier"));
        assertThat(firms(s[1])).containsExactly(firmB.getName());
        assertThat(changes(s[1])).containsExactly(Map.entry("Role", Arrays.asList("Cashier", "Manager")));
        assertThat(firms(s[2])).containsExactlyInAnyOrder(firmA.getName(), firmB.getName());
        assertThat(s[2].path("actorRole").isNull()).as("Cashier in A, Manager in B").isTrue();
        assertThat(changes(s[2])).containsExactly(Map.entry("Mobile", Arrays.asList(null, "9876543210")));
        assertThat(firms(s[3])).containsExactlyInAnyOrder(firmA.getName(), firmB.getName());
        assertThat(changes(s[3])).containsExactly(Map.entry("Can sign in", Arrays.asList("Yes", "No")));

        // Someone added before the log began: their own date, nobody named.
        JsonNode m = body(call(owner, null, GET("/api/v1/people/" + mixed.getId() + "/history")));
        assertThat(m.path("addedByName").isNull()).isTrue();
        assertThat(m.path("addedAt").asString()).isNotBlank();

        // Only their owner: another owner gets "not found", staff are refused.
        assertThat(status(call(otherOwner, null, GET("/api/v1/people/" + id + "/history")))).isEqualTo(404);
        assertThat(status(call(cashier, null, GET("/api/v1/people/" + id + "/history")))).isEqualTo(403);
        assertThat(status(call(cashier, firmA, GET("/api/v1/people/" + id + "/history")))).isEqualTo(403);
    }
}
