package com.server.multifirm;

import tools.jackson.databind.JsonNode;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.MediaType;
import org.springframework.jdbc.datasource.init.ScriptUtils;
import org.springframework.test.web.servlet.MvcResult;

import javax.sql.DataSource;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

/**
 * Bills keep each line's unit (29 Oct 2026). "Whatever the unit of the product is, the bill is
 * made in that unit, whether it is piece, box, bag or anything", with no conversion between units.
 * Each bill, purchase and order line keeps the unit it was made in, so changing a product's unit
 * later never changes an old bill; the bill shows "2 bag" everywhere it's shared (its page, the
 * public link, the PDF, the WhatsApp text); a custom line may give its own unit; older lines take
 * their product's unit once from data.sql.
 */
class BillUnitTest extends VerifyFixtures {

    @Autowired private DataSource dataSource;

    /** A product of firm A in {@code unit} at {@code price}, with 100 in stock. */
    private long product(String name, String unit, long price) throws Exception {
        MvcResult r = call(owner, firmA, post("/api/v1/products"), Map.of(
                "name", name + " " + run + " " + seq(), "sellingPrice", price, "stockQuantity", 100, "unit", unit));
        assertStatus(r, 201);
        return body(r).path("id").asLong();
    }

    private JsonNode productJson(long id) throws Exception {
        MvcResult r = call(owner, firmA, get("/api/v1/products/" + id));
        assertStatus(r, 200);
        return body(r);
    }

    /** The product's unit changed on the Products page (name and price sent as the form sends them). */
    private void changeUnit(long productId, String unit) throws Exception {
        JsonNode p = productJson(productId);
        MvcResult r = call(owner, firmA, put("/api/v1/products/" + productId), Map.of(
                "name", p.path("name").asString(), "sellingPrice", p.path("sellingPrice").decimalValue(), "unit", unit));
        assertStatus(r, 200);
        assertThat(body(r).path("unit").asString()).isEqualTo(unit);
    }

    private static Map<String, Object> line(long productId, String quantity) {
        return Map.of("productId", productId, "quantity", new BigDecimal(quantity));
    }

    private static Map<String, Object> custom(String name, String quantity, long price, String unit) {
        Map<String, Object> l = new HashMap<>();
        l.put("customName", name);
        l.put("quantity", new BigDecimal(quantity));
        l.put("unitPrice", price);
        if (unit != null) l.put("unit", unit);
        return l;
    }

    /** A bill of these lines to customer A, nothing paid. */
    private JsonNode bill(List<Map<String, Object>> items) throws Exception {
        MvcResult r = call(owner, firmA, post("/api/v1/bills"), Map.of(
                "customerId", customerA.getId(), "paidAmount", 0, "items", items));
        assertStatus(r, 201);
        return body(r);
    }

    private JsonNode billJson(long id) throws Exception {
        MvcResult r = call(owner, firmA, get("/api/v1/bills/" + id));
        assertStatus(r, 200);
        return body(r);
    }

    /** The bill's line for this product. */
    private static JsonNode lineOf(JsonNode bill, long productId) {
        for (JsonNode i : bill.path("items")) if (i.path("productId").asLong() == productId) return i;
        throw new AssertionError("no line for product " + productId + " in " + bill);
    }

    private static JsonNode lineNamed(JsonNode bill, String name) {
        for (JsonNode i : bill.path("items")) if (i.path("productName").asString().equals(name)) return i;
        throw new AssertionError("no line " + name + " in " + bill);
    }

    private String shareText(long billId) throws Exception {
        return body(call(owner, firmA, get("/api/v1/bills/" + billId + "/share-text"))).path("text").asString();
    }

    private String pdfText(long billId) throws Exception {
        MvcResult pdf = call(owner, firmA, get("/api/v1/bills/" + billId + "/pdf"));
        assertStatus(pdf, 200);
        try (PDDocument doc = Loader.loadPDF(pdf.getResponse().getContentAsByteArray())) {
            return new PDFTextStripper().getText(doc);
        }
    }

    // ------------------------------------------------------------------ bills

    @Test
    void aBillLine_keepsTheProductsUnit() throws Exception {
        long atta = product("Atta", "bag", 300);
        long haldi = product("Haldi", "kg", 40);
        long maggi = product("Maggi", "box", 120);

        JsonNode bill = bill(List.of(line(atta, "2"), line(haldi, "2.5"), line(maggi, "1")));
        assertThat(lineOf(bill, atta).path("unit").asString()).isEqualTo("bag");
        assertThat(lineOf(bill, haldi).path("unit").asString()).isEqualTo("kg");
        assertThat(lineOf(bill, maggi).path("unit").asString()).isEqualTo("box");
        long id = bill.path("id").asLong();
        assertThat(jdbc.queryForList("SELECT unit FROM bill_items WHERE bill_id = ? ORDER BY id", String.class, id))
                .containsExactly("bag", "kg", "box");

        // Shared, the bill reads "2 bag", "2.5 kg", "1 box".
        String share = shareText(id);
        assertThat(share).contains(" × 2 bag @ Rs 300", " × 2.5 kg @ Rs 40", " × 1 box @ Rs 120");
        assertThat(pdfText(id)).contains("2 bag", "2.5 kg", "1 box");
    }

    @Test
    void changingAProductsUnit_leavesOldBills_andNewBillsTakeTheNewUnit() throws Exception {
        long atta = product("Atta", "bag", 300);
        long old = bill(List.of(line(atta, "2"))).path("id").asLong();

        changeUnit(atta, "kg");

        JsonNode oldBill = billJson(old);
        assertThat(lineOf(oldBill, atta).path("unit").asString()).as("the old bill").isEqualTo("bag");
        assertThat(shareText(old)).contains(" × 2 bag @");
        assertThat(pdfText(old)).contains("2 bag").doesNotContain("2 kg");

        JsonNode fresh = bill(List.of(line(atta, "3")));
        assertThat(lineOf(fresh, atta).path("unit").asString()).as("a new bill").isEqualTo("kg");
        assertThat(shareText(fresh.path("id").asLong())).contains(" × 3 kg @");
    }

    @Test
    void aCustomLine_takesTheUnitItWasGiven_orNone() throws Exception {
        String loose = "Loose rice " + run;
        String plain = "Packing " + run;
        String blank = "Twine " + run;
        String longUnit = "Sack " + run;
        JsonNode bill = bill(List.of(
                custom(loose, "2.5", 60, "  kg  "),
                custom(plain, "1", 20, null),
                custom(blank, "3", 10, "   "),
                custom(longUnit, "1", 500, "big sack of fifty kilos")));
        assertThat(lineNamed(bill, loose).path("unit").asString()).isEqualTo("kg");
        assertThat(lineNamed(bill, plain).path("unit").isNull()).as("no unit given").isTrue();
        assertThat(lineNamed(bill, blank).path("unit").isNull()).as("a blank unit is none").isTrue();
        assertThat(lineNamed(bill, longUnit).path("unit").asString()).as("at most 20 characters").isEqualTo("big sack of fifty ki");

        String share = shareText(bill.path("id").asLong());
        assertThat(share).contains(loose + " × 2.5 kg @", plain + " × 1 @", blank + " × 3 @");
        assertThat(pdfText(bill.path("id").asLong())).contains("2.5 kg");
    }

    @Test
    void editingABill_keepsEachLinesStoredUnit_aNewProductTakesItsOwn() throws Exception {
        long atta = product("Atta", "bag", 300);
        long maggi = product("Maggi", "box", 120);
        String loose = "Loose rice " + run;
        JsonNode bill = bill(List.of(line(atta, "2"), custom(loose, "1", 60, "kg")));
        long id = bill.path("id").asLong();

        changeUnit(atta, "kg");

        // Atta's quantity changes and Maggi is added; the custom line comes back with its unit.
        MvcResult r = call(owner, firmA, put("/api/v1/bills/" + id), Map.of(
                "customerId", customerA.getId(),
                "items", List.of(line(atta, "3"), line(maggi, "1"), custom(loose, "1", 60, "kg"))));
        assertStatus(r, 200);
        JsonNode edited = body(r);
        assertThat(lineOf(edited, atta).path("quantity").decimalValue()).isEqualByComparingTo("3");
        assertThat(lineOf(edited, atta).path("unit").asString()).as("kept from the bill").isEqualTo("bag");
        assertThat(lineOf(edited, maggi).path("unit").asString()).as("new to the bill").isEqualTo("box");
        assertThat(lineNamed(edited, loose).path("unit").asString()).isEqualTo("kg");
        assertThat(lineOf(billJson(id), atta).path("unit").asString()).isEqualTo("bag");
    }

    @Test
    void theBillsPublicLink_showsEachLinesUnit() throws Exception {
        long atta = product("Atta", "bag", 300);
        long haldi = product("Haldi", "kg", 40);
        long id = bill(List.of(line(atta, "2"), line(haldi, "2.5"), custom("Packing " + run, "1", 20, null)))
                .path("id").asLong();

        MvcResult share = mvc.perform(as(owner, firmA, post("/api/v1/bills/" + id + "/whatsapp/send"))
                .header("Origin", "http://localhost").content("{}")).andReturn();
        assertStatus(share, 200);
        String token = body(share).path("token").asString();

        MvcResult page = mvc.perform(get("/api/v1/public/bills/" + token)
                .with(x -> { x.setRemoteAddr("10.56.0." + ThreadLocalRandom.current().nextInt(1, 250)); return x; })).andReturn();
        assertStatus(page, 200);
        JsonNode items = body(page).path("items");
        assertThat(items.get(0).path("unit").asString()).isEqualTo("bag");
        assertThat(items.get(0).path("quantity").decimalValue()).isEqualByComparingTo("2");
        assertThat(items.get(1).path("unit").asString()).isEqualTo("kg");
        assertThat(items.get(2).path("unit").isNull()).isTrue();
    }

    @Test
    void aReturn_showsTheLinesUnit() throws Exception {
        long atta = product("Atta", "bag", 300);
        JsonNode bill = bill(List.of(line(atta, "3")));
        long id = bill.path("id").asLong();
        long itemId = lineOf(bill, atta).path("id").asLong();

        MvcResult r = call(owner, firmA, post("/api/v1/bills/" + id + "/returns"), Map.of(
                "items", List.of(Map.of("billItemId", itemId, "quantity", 1)), "restock", true));
        assertThat(r.getResponse().getStatus()).as(r.getResponse().getContentAsString()).isIn(200, 201);
        JsonNode after = billJson(id);
        assertThat(after.path("returns").get(0).path("items").get(0).path("unit").asString()).isEqualTo("bag");
        assertThat(pdfText(id)).contains("1 bag returned");
    }

    // ------------------------------------------------------------------ purchases and orders

    @Test
    void aPurchaseLine_keepsTheUnitItWasBoughtIn() throws Exception {
        long atta = product("Atta", "bag", 300);
        long supplier = supplier(firmA, "Mill");
        long purchase = duePurchase(firmA, supplier, atta, 10, 250).path("id").asLong();
        MvcResult r = call(owner, firmA, get("/api/v1/purchases/" + purchase));
        assertStatus(r, 200);
        assertThat(body(r).path("items").get(0).path("unit").asString()).isEqualTo("bag");

        changeUnit(atta, "kg");
        assertThat(body(call(owner, firmA, get("/api/v1/purchases/" + purchase))).path("items").get(0).path("unit").asString())
                .as("the old purchase").isEqualTo("bag");
        JsonNode fresh = duePurchase(firmA, supplier, atta, 5, 250);
        assertThat(fresh.path("items").get(0).path("unit").asString()).as("a new purchase").isEqualTo("kg");

        // A purchase plan shows the product's unit of the day (it's bought in that unit).
        MvcResult plan = call(owner, firmA, post("/api/v1/purchase-plans"), Map.of("productId", atta, "quantity", 4));
        assertThat(plan.getResponse().getStatus()).as(plan.getResponse().getContentAsString()).isIn(200, 201);
        assertThat(body(plan).path("unit").asString()).isEqualTo("kg");
    }

    // ------------------------------------------------------------------ products

    @Test
    void aProductsUnit_isTrimmed_blankIsPC_andAtMost20Characters() throws Exception {
        assertThat(productJson(product("Rice", "  bag  ", 50)).path("unit").asString()).isEqualTo("bag");
        assertThat(productJson(product("Dal", "   ", 50)).path("unit").asString()).isEqualTo("PC");
        MvcResult noUnit = call(owner, firmA, post("/api/v1/products"), Map.of(
                "name", "Salt " + run + " " + seq(), "sellingPrice", 20, "stockQuantity", 5));
        assertStatus(noUnit, 201);
        assertThat(body(noUnit).path("unit").asString()).isEqualTo("PC");

        MvcResult tooLong = call(owner, firmA, post("/api/v1/products"), Map.of(
                "name", "Oil " + run + " " + seq(), "sellingPrice", 20, "unit", "a unit far too long to keep"));
        assertStatus(tooLong, 400);

        long rice = product("Rice", "bag", 50);
        changeUnit(rice, "quintal");
        JsonNode p = productJson(rice);
        MvcResult blank = call(owner, firmA, put("/api/v1/products/" + rice), Map.of(
                "name", p.path("name").asString(), "sellingPrice", 50, "unit", " "));
        assertStatus(blank, 200);
        assertThat(body(blank).path("unit").asString()).isEqualTo("PC");
    }

    // ------------------------------------------------------------------ older lines

    private static List<String> units(Statement s, String sql) throws Exception {
        List<String> out = new java.util.ArrayList<>();
        try (ResultSet rs = s.executeQuery(sql)) {
            while (rs.next()) out.add(rs.getString(1));
        }
        return out;
    }
}
