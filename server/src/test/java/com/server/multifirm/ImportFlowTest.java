package com.server.multifirm;

import tools.jackson.databind.JsonNode;
import com.server.model.Shop;
import com.server.model.User;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MvcResult;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;

/**
 * Importing from Tally and Busy end to end (26 Oct 2026), through the import buttons on the
 * Customers, Suppliers and Products pages: each takes that list from the file. Customers come
 * with their details only, never a due (27 Oct 2026); suppliers keep their opening balance. Importing again
 * adds nothing twice, a record the database refuses is listed while the others still go in, a bad
 * file is refused with the reason (never a server error), and the CSVs the buttons read before
 * still go through their old reader.
 */
class ImportFlowTest extends VerifyFixtures {

    private static byte[] tallyUtf16() throws Exception {
        return tallyUtf16("/imports/tally-masters.xml");
    }

    /** A Tally fixture as Tally writes it: UTF-16 little-endian with a byte-order mark. */
    private static byte[] tallyUtf16(String resource) throws Exception {
        try (InputStream in = ImportFlowTest.class.getResourceAsStream(resource)) {
            String text = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            out.write(0xFF);
            out.write(0xFE);
            out.writeBytes(text.getBytes(StandardCharsets.UTF_16LE));
            return out.toByteArray();
        }
    }

    /** The page's import button: {@code list} is "customers", "suppliers" or "products". */
    private MvcResult upload(User u, Shop firm, String list, String name, byte[] bytes) throws Exception {
        return listImport(u, firm, list, name, "application/octet-stream", bytes, null);
    }

    private JsonNode imported(Shop firm, String list, String name, byte[] bytes) throws Exception {
        MvcResult r = upload(owner, firm, list, name, bytes);
        assertStatus(r, 201);
        return body(r);
    }

    private BigDecimal due(Shop firm, String table, String name) {
        return jdbc.queryForObject("SELECT total_due FROM " + table + " WHERE shop_id = ? AND name = ?", BigDecimal.class, firm.getId(), name);
    }

    @Test
    void aTallyExport_goesInPageByPage_andImportingAgainAddsNothing() throws Exception {
        JsonNode customers = imported(firmA, "customers", "Master.xml", tallyUtf16());
        assertThat(customers.path("imported").asInt()).isEqualTo(4);
        assertThat(customers.path("errors").toString()).contains("Ledger 'Broken Ledger'").doesNotContain("Cut Off Item");
        assertThat(due(firmA, "customers", "Sharma Kirana Store")).as("details only: Tally's Rs 10,000 isn't a due")
                .isEqualByComparingTo("0");
        assertThat(jdbc.queryForObject("SELECT phone FROM customers WHERE shop_id = ? AND name = ?", String.class,
                firmA.getId(), "Sharma Kirana Store")).isEqualTo("9876543210");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM suppliers WHERE shop_id = ? AND name = 'Mahesh Salt Co'",
                Integer.class, firmA.getId())).as("the Customers page adds no suppliers").isZero();
        assertThat(jdbc.queryForObject("SELECT details FROM audit_log WHERE shop_id = ? AND action = 'CUSTOMERS_IMPORTED' "
                + "ORDER BY id DESC LIMIT 1", String.class, firmA.getId())).isEqualTo("4 customers · from Tally XML");

        assertThat(imported(firmA, "suppliers", "Master.xml", tallyUtf16()).path("imported").asInt()).isEqualTo(1);
        assertThat(due(firmA, "suppliers", "Mahesh Salt Co")).isEqualByComparingTo("125000");

        JsonNode products = imported(firmA, "products", "Master.xml", tallyUtf16());
        assertThat(products.path("imported").asInt()).isEqualTo(4);
        assertThat(products.path("errors").toString()).contains("Stock item 'Cut Off Item'").doesNotContain("Broken Ledger");
        Map<String, Object> atta = jdbc.queryForMap("SELECT id, selling_price, cost_price, stock_quantity, is_incomplete AS incomplete, unit "
                + "FROM products WHERE shop_id = ? AND name = ?", firmA.getId(), "Aashirvaad Atta 10kg");
        assertThat((BigDecimal) atta.get("selling_price")).isEqualByComparingTo("430");
        assertThat((BigDecimal) atta.get("cost_price")).isEqualByComparingTo("265.50");
        assertThat((BigDecimal) atta.get("stock_quantity")).isEqualByComparingTo("118");
        assertThat(atta.get("incomplete")).isEqualTo(false);
        List<Map<String, Object>> stock = jdbc.queryForList("SELECT w.name, ws.quantity, w.is_default FROM warehouse_stock ws "
                + "JOIN warehouses w ON w.id = ws.warehouse_id WHERE ws.product_id = ? ORDER BY w.is_default DESC", atta.get("id"));
        assertThat(stock).hasSize(2);
        assertThat((BigDecimal) stock.get(0).get("quantity")).isEqualByComparingTo("100");
        assertThat(stock.get(1)).containsEntry("name", "Godown 2");
        assertThat((BigDecimal) stock.get(1).get("quantity")).isEqualByComparingTo("18");
        // " 50.500 kg" of haldi goes in as 50.5 kg: parts of a unit are kept (27 Oct 2026).
        assertThat(jdbc.queryForObject("SELECT stock_quantity FROM products WHERE shop_id = ? AND name = ?",
                BigDecimal.class, firmA.getId(), "हल्दी पाउडर 1 किग्रा")).isEqualByComparingTo("50.5");
        assertThat(jdbc.queryForObject("SELECT ws.quantity FROM warehouse_stock ws JOIN products p ON p.id = ws.product_id "
                + "WHERE p.shop_id = ? AND p.name = ?", BigDecimal.class, firmA.getId(), "हल्दी पाउडर 1 किग्रा"))
                .isEqualByComparingTo("50.5");
        assertThat(jdbc.queryForObject("SELECT is_incomplete FROM products WHERE shop_id = ? AND name = ?", Boolean.class,
                firmA.getId(), "Maggi Noodles")).as("no selling price: a draft").isTrue();
        // Tally's compound unit "Box of 10 Nos" is the product's unit Box (29 Oct 2026).
        assertThat(jdbc.queryForObject("SELECT unit FROM products WHERE shop_id = ? AND name = ?", String.class,
                firmA.getId(), "Maggi Noodles")).isEqualTo("Box");

        JsonNode again = imported(firmA, "customers", "Master.xml", tallyUtf16());
        assertThat(again.path("imported").asInt()).isZero();
        assertThat(again.path("skipped").asInt()).isEqualTo(4);
        assertThat(again.path("skippedNames").toString()).contains("Sharma Kirana Store");
        // A product already in Munim is updated, not skipped (the review's "Update" is the default since
        // PR #55): nothing new is added.
        JsonNode productsAgain = imported(firmA, "products", "Master.xml", tallyUtf16());
        assertThat(productsAgain.path("imported").asInt()).as(productsAgain.toString()).isZero();
        assertThat(productsAgain.path("updated").asInt()).as(productsAgain.toString()).isEqualTo(4);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM products WHERE shop_id = ? AND name = 'Aashirvaad Atta 10kg'",
                Integer.class, firmA.getId())).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM customers WHERE shop_id = ?", Integer.class, firmA.getId()))
                .isEqualTo(5); // the fixture's customer A + 4
    }

    /**
     * Tally's compound units ("Box of 12 Nos") go in in the unit the stock is written in, at the
     * price for that unit, with no conversion (30 Oct 2026): "30 Nos" at 4.00/Nos is 30 Nos at 4.
     */
    @Test
    void tallyCompoundUnits_goInInTheUnitTheirStockIsWrittenIn() throws Exception {
        JsonNode products = imported(firmB, "products", "Master.xml", tallyUtf16("/imports/tally-compound-units.xml"));
        assertThat(products.path("imported").asInt()).isEqualTo(9);
        String read = "SELECT unit, selling_price, stock_quantity FROM products WHERE shop_id = ? AND name = ?";

        Map<String, Object> bourbon = jdbc.queryForMap(read, firmB.getId(), "Bourbon");
        assertThat(bourbon.get("unit")).isEqualTo("Nos");
        assertThat((BigDecimal) bourbon.get("selling_price")).isEqualByComparingTo("4");
        assertThat((BigDecimal) bourbon.get("stock_quantity")).isEqualByComparingTo("30");

        Map<String, Object> monaco = jdbc.queryForMap(read, firmB.getId(), "Monaco");
        assertThat(monaco.get("unit")).isEqualTo("Box");
        assertThat((BigDecimal) monaco.get("selling_price")).isEqualByComparingTo("48");
        assertThat((BigDecimal) monaco.get("stock_quantity")).isEqualByComparingTo("10");

        Map<String, Object> parle = jdbc.queryForMap(read, firmB.getId(), "Parle-G Biscuit");
        assertThat(parle.get("unit")).isEqualTo("Box");
        assertThat((BigDecimal) parle.get("stock_quantity")).as("8 Box (6 loose Nos left out) + 2 Box").isEqualByComparingTo("10");

        assertThat(jdbc.queryForObject("SELECT unit FROM products WHERE shop_id = ? AND name = ?", String.class,
                firmB.getId(), "Toor Dal 30kg")).isEqualTo("Bag");
    }

    @Test
    void aRecordTheDatabaseRefuses_isListed_andEveryOtherRecordGoesIn() throws Exception {
        jdbc.execute("CREATE OR REPLACE FUNCTION import_test_refuse() RETURNS trigger AS 'BEGIN "
                + "IF NEW.name LIKE ''Refuse me%'' THEN RAISE EXCEPTION ''refused by the test''; END IF; RETURN NEW; END' LANGUAGE plpgsql");
        jdbc.execute("DROP TRIGGER IF EXISTS import_test_refuse ON customers");
        jdbc.execute("CREATE TRIGGER import_test_refuse BEFORE INSERT ON customers FOR EACH ROW EXECUTE FUNCTION import_test_refuse()");
        try {
            StringBuilder csv = new StringBuilder("Account Name,Op. Bal.,Dr/Cr\n");
            for (String n : List.of("Good One " + run, "Refuse me " + run, "Good Two " + run)) csv.append(n).append(",100,Dr\n");
            JsonNode result = imported(firmA, "customers", "accounts.csv", csv.toString().getBytes(StandardCharsets.UTF_8));
            assertThat(result.path("imported").asInt()).isEqualTo(2);
            assertThat(result.path("errors")).hasSize(1);
            assertThat(result.path("errors").get(0).asString()).startsWith("Refuse me " + run + ": ");
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM customers WHERE shop_id = ? AND name LIKE 'Good %'",
                    Integer.class, firmA.getId())).isEqualTo(2);
        } finally {
            jdbc.execute("DROP TRIGGER IF EXISTS import_test_refuse ON customers");
            jdbc.execute("DROP FUNCTION IF EXISTS import_test_refuse()");
        }
    }

    @Test
    void busyListsAsCsv_goIn_withUnsortedAccountsTakenByThePage() throws Exception {
        String accounts = "Account List\nAccount Name,Mobile No.,Op. Bal.,Dr/Cr\n"
                + "Kumar Stores,98260 11111,\"2,500.00\",Dr\nPatel Oils,,\"1,200.00\",Dr\nTotal,,\"3,700.00\",\n";
        JsonNode result = imported(firmB, "customers", "accounts.csv", accounts.getBytes(StandardCharsets.UTF_8));
        assertThat(result.path("imported").asInt()).isEqualTo(2);
        assertThat(due(firmB, "customers", "Kumar Stores")).as("details only: Busy's Rs 2,500 isn't a due")
                .isEqualByComparingTo("0");
        assertThat(jdbc.queryForObject("SELECT phone FROM customers WHERE shop_id = ? AND name = 'Kumar Stores'",
                String.class, firmB.getId())).isEqualTo("9826011111");

        String suppliers = "Account List\nAccount Name,Op. Bal.,Dr/Cr\nBharat Oil Mills,\"40,000.00\",Cr\n";
        assertThat(imported(firmB, "suppliers", "creditors.csv", suppliers.getBytes(StandardCharsets.UTF_8))
                .path("imported").asInt()).isEqualTo(1);
        assertThat(due(firmB, "suppliers", "Bharat Oil Mills")).isEqualByComparingTo("40000");

        // With an MRP: since 13 Nov 2026 a products import needs one for each product.
        String items = "Item Name,Unit,Sale Price,MRP,Op. Stock,Material Centre\n"
                + "Basmati Rice 25kg,Bag,\"1,850.00\",1900,40,Main Store\nBasmati Rice 25kg,Bag,\"1,850.00\",1900,12,Back Godown\n";
        assertThat(imported(firmB, "products", "items.csv", items.getBytes(StandardCharsets.UTF_8))
                .path("imported").asInt()).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT stock_quantity FROM products WHERE shop_id = ? AND name = 'Basmati Rice 25kg'",
                Integer.class, firmB.getId())).isEqualTo(52);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM warehouses WHERE shop_id = ? AND name = 'Back Godown'",
                Integer.class, firmB.getId())).isEqualTo(1);
    }

    /**
     * The CSVs the buttons read before still go in: through the universal import once its readers
     * are in (3 Nov 2026: "1 customers · from CSV"), through the old reader before ("1 customers").
     */
    @Test
    void theCsvsTheButtonsReadBefore_stillGoThroughTheirOldReader() throws Exception {
        String csv = "name,phone,city\nOld Way " + run + ",9000000001,Indore\n";
        JsonNode result = imported(firmA, "customers", "customers.csv", csv.getBytes(StandardCharsets.UTF_8));
        assertThat(result.path("imported").asInt()).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT details FROM audit_log WHERE shop_id = ? AND action = 'CUSTOMERS_IMPORTED' "
                + "ORDER BY id DESC LIMIT 1", String.class, firmA.getId())).startsWith("1 customers");

        // Parts of a unit go in as they are (27 Oct 2026); a quantity that isn't a number is still reported.
        String items = "name,quantity,mrp,sale price\nOld Item " + run + ",12.5,20,18\nBad Item " + run + ",twelve,20,18\n";
        JsonNode products = imported(firmA, "products", "items.csv", items.getBytes(StandardCharsets.UTF_8));
        assertThat(products.path("imported").asInt()).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT stock_quantity FROM products WHERE shop_id = ? AND name = ?",
                BigDecimal.class, firmA.getId(), "Old Item " + run)).isEqualByComparingTo("12.5");
        assertThat(products.path("errors")).hasSize(1);
        assertThat(products.path("errors").get(0).asString()).as("never imported with a made-up quantity").contains("Bad Item");
    }

    @Test
    void aMobileAlreadyUsed_isLeftOff_theNewCustomer() throws Exception {
        jdbc.update("UPDATE customers SET phone = '9876543210' WHERE id = ?", customerA.getId());
        assertThat(imported(firmA, "customers", "Master.xml", tallyUtf16()).path("imported").asInt()).isEqualTo(4);
        assertThat(jdbc.queryForObject("SELECT phone FROM customers WHERE shop_id = ? AND name = 'Sharma Kirana Store'",
                String.class, firmA.getId())).isNull();
    }

    @Test
    void badFiles_areRefusedWithTheReason_andAZipWorks() throws Exception {
        byte[] noise = new byte[100_000];
        new Random(11).nextBytes(noise);
        for (String name : List.of("Master.xml", "items.xlsx", "list.csv", "data.zip")) {
            for (String list : List.of("customers", "suppliers", "products")) {
                MvcResult r = upload(owner, firmA, list, name, noise);
                assertThat(r.getResponse().getStatus()).as(list + " " + name).isEqualTo(400);
                assertThat(body(r).path("error").asString()).as(list + " " + name).isNotBlank();
            }
        }

        String items = "Item Name,Unit,Sale Price\nTata Salt 1kg,Pkt,28\n";
        MvcResult wrongPage = upload(owner, firmA, "customers", "items.csv", items.getBytes(StandardCharsets.UTF_8));
        assertStatus(wrongPage, 400);
        // The AI reads a file for one list only (8 Nov 2026), so the refusal no longer names the other lists it has.
        assertThat(body(wrongPage).path("error").asString()).isEqualTo("This file has no customers.");

        ByteArrayOutputStream zip = new ByteArrayOutputStream();
        try (ZipOutputStream z = new ZipOutputStream(zip)) {
            z.putNextEntry(new ZipEntry("__MACOSX/._Master.xml"));
            z.write(new byte[] {0, 1});
            z.putNextEntry(new ZipEntry("Tally Export/Master.xml"));
            z.write(tallyUtf16());
        }
        assertThat(imported(firmA, "customers", "Master.zip", zip.toByteArray()).path("imported").asInt()).isEqualTo(4);

        assertThat(upload(owner, firmA, "customers", "Master.xml", new byte[0]).getResponse().getStatus()).isEqualTo(400);
    }

    @Test
    void whoMayImport_isWhoMayAddToThatList() throws Exception {
        assertThat(upload(cashier, firmA, "customers", "Master.xml", tallyUtf16()).getResponse().getStatus()).isEqualTo(403);
        assertThat(upload(cashier, firmA, "products", "Master.xml", tallyUtf16()).getResponse().getStatus())
                .as("a Cashier: products are the Owner's and a Manager's").isEqualTo(403);
        assertThat(upload(mixed, firmB, "products", "Master.xml", tallyUtf16()).getResponse().getStatus())
                .as("a Manager adds products (27 Oct 2026)").isEqualTo(201);
        assertThat(upload(mixed, firmB, "customers", "Master.xml", tallyUtf16()).getResponse().getStatus())
                .as("a Manager adds customers").isEqualTo(201);
    }
}
