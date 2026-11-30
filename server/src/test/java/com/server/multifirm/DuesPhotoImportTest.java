package com.server.multifirm;

import tools.jackson.databind.JsonNode;
import com.server.model.Customer;
import com.server.model.Shop;
import com.server.model.User;
import com.server.service.BillImageParserService;
import com.server.service.DuesPhotoReader;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockMultipartHttpServletRequestBuilder;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * Import Dues from photos (27 Oct 2026), the Customers page: photos of the paper dues register
 * are read by the vision model (mocked here: no Sarvam calls in tests), each line matched to a
 * customer of the firm by mobile, else by name, with close spellings only suggested; then the
 * checked lines are saved as opening dues, each numbered by Munim (OpeningDueNumberTest), with the
 * bill number written on the paper kept as a note. Importing the same bills again adds nothing,
 * the firm's sales and bills don't change, other firms' customers are never matched or touched,
 * and only people who manage customers can read photos or save.
 */
class DuesPhotoImportTest extends VerifyFixtures {

    @Autowired private DuesPhotoReader reader;
    /** Stands in for the Sarvam vision model; swapped into the shared test context, not a new one. */
    private final BillImageParserService vision = Mockito.mock(BillImageParserService.class);
    private Object realVision;

    private Customer sharma, gupta, ramesh;
    private final LocalDate today = LocalDate.now();

    @BeforeEach
    void customers() {
        realVision = ReflectionTestUtils.getField(reader, "vision");
        ReflectionTestUtils.setField(reader, "vision", vision);
        when(vision.configured()).thenReturn(true);
        sharma = customers.save(Customer.builder().name("Sharma Kirana Store").phone("9876500001").city("Indore").shop(firmA).build());
        gupta = customers.save(Customer.builder().name("Gupta General Store").shop(firmA).build());
        ramesh = customers.save(Customer.builder().name("Ramesh Provision Store").phone("9876500003").shop(firmA).build());
        // Firm B has a customer with Sharma's mobile: never matched from firm A.
        customers.save(Customer.builder().name("Sharma Kirana Store").phone("9876500009").shop(firmB).build());
    }

    @AfterEach
    void realVision() {
        ReflectionTestUtils.setField(reader, "vision", realVision);
    }

    private static Map<String, Object> line(String name, String english, String mobile, String ref, String date,
                                            String dateText, Object amount, boolean readable, String text) {
        Map<String, Object> m = new HashMap<>();
        m.put("name", name);
        m.put("name_english", english);
        m.put("mobile", mobile);
        m.put("reference", ref);
        m.put("date", date);
        m.put("date_text", dateText);
        m.put("amount", amount);
        m.put("readable", readable);
        m.put("text", text);
        return m;
    }

    /** The vision model's answers, one per photo read, in turn (the mock stands in for Sarvam). */
    private void modelSays(String... answers) throws Exception {
        var stub = when(vision.read(any(), anyString(), anyString(), anyString(), anyInt(), any()));
        for (String a : answers) stub = stub.thenReturn(a);
    }

    private String answer(Map<?, ?>... lines) throws Exception {
        return json.writeValueAsString(List.of(lines));
    }

    private MvcResult read(User u, Shop firm, MockMultipartFile... photos) throws Exception {
        MockMultipartHttpServletRequestBuilder req = multipart("/api/v1/customers/opening-dues/read");
        for (MockMultipartFile p : photos) req.file(p);
        return mvc.perform(req.cookie(cookie(u)).header("X-Shop-Id", firm.getId())).andReturn();
    }

    private static MockMultipartFile photo(String name) {
        return new MockMultipartFile("photos", name, "image/jpeg", new byte[]{(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, 1, 2, 3});
    }

    /** A line as the review saves it: {@code written} is the bill number the photo showed (null for none). */
    private static Map<String, Object> due(long customerId, String written, LocalDate date, long amount, String source) {
        Map<String, Object> m = new HashMap<>();
        m.put("customerId", customerId);
        m.put("writtenRef", written);
        m.put("billDate", date != null ? date.toString() : null);
        m.put("amount", amount);
        m.put("source", source);
        return m;
    }

    private JsonNode save(List<Map<String, Object>> lines) throws Exception {
        MvcResult r = call(owner, firmA, post("/api/v1/customers/opening-dues"), Map.of("lines", lines));
        assertStatus(r, 201);
        return body(r);
    }

    private int openingDues(Shop firm) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM customer_opening_dues WHERE shop_id = ?", Integer.class, firm.getId());
    }

    /** The customer's opening dues as "number written-number date amount", in the order saved. */
    private List<String> duesOf(Customer c) {
        return jdbc.query("SELECT reference, written_ref, bill_date, amount FROM customer_opening_dues WHERE customer_id = ? ORDER BY id",
                (rs, i) -> rs.getString(1) + " " + rs.getString(2) + " " + rs.getString(3) + " " + rs.getBigDecimal(4).intValue(),
                c.getId());
    }

    private static String od(LocalDate day, int n) {
        return "OD-" + day.format(DateTimeFormatter.ofPattern("dd-MM-yy")) + "-" + String.format("%04d", n);
    }

    @Test
    void photoLines_matchByMobileThenName_closeSpellingsAreOnlySuggested_andNothingIsSaved() throws Exception {
        LocalDate d = today.minusDays(15);
        String written = d.format(DateTimeFormatter.ofPattern("dd/MM/yy"));
        modelSays(answer(
                        line("Sharma Kirana", "Sharma Kirana", "+91 98765 00001", "#112", d.toString(), written, 6000, true, null),
                        line("gupta  general store.", "gupta general store", "", "140", "", written, "7,500", true, null),
                        line("Ramesh K.", "Ramesh K.", "", "", "", "", 2300, true, null),
                        line(null, null, "", "", "", "", 0, false, "Gup.. ?? 4,5?0"),
                        line("रमेश प्रोविजन स्टोर", "Ramesh Provision Store", "", "77", "", "", 9800, true, null),
                        line("Gupta General Store", "Gupta General Store", "9999999999", "81", "", "", 1250, true, null)),
                "not json at all");

        MvcResult r = read(owner, firmA, photo("khata-page-1.jpg"), photo("khata-page-2.jpg"),
                new MockMultipartFile("photos", "notes.txt", "text/plain", "hello".getBytes()));
        assertStatus(r, 200);
        JsonNode body = body(r);
        JsonNode photos = body.path("photos");
        assertThat(photos.get(0).path("lines").asInt()).isEqualTo(6);
        assertThat(photos.get(0).path("error").isNull()).isTrue();
        assertThat(photos.get(1).path("error").asString()).contains("couldn't be read");
        // Any file is read now (universal import, 3 Nov 2026): one with no list of dues in it says so.
        assertThat(photos.get(2).path("lines").asInt()).isZero();
        assertThat(photos.get(2).path("error").asString()).isNotBlank();

        JsonNode lines = body.path("lines");
        assertThat(lines).hasSize(6);
        JsonNode byMobile = lines.get(0);
        assertThat(byMobile.path("customerId").asLong()).isEqualTo(sharma.getId());
        assertThat(byMobile.path("matchedBy").asString()).isEqualTo("MOBILE");
        assertThat(byMobile.path("mobile").asString()).isEqualTo("9876500001");
        assertThat(byMobile.path("date").asString()).isEqualTo(d.toString());
        assertThat(byMobile.path("line").asInt()).isEqualTo(1);
        assertThat(byMobile.path("alreadyThere").asBoolean()).isFalse();
        assertThat(byMobile.path("writtenRef").asString()).as("the number written on the paper, as a note").isEqualTo("#112");
        assertThat(byMobile.has("reference")).as("Munim numbers it when it's saved").isFalse();

        JsonNode byName = lines.get(1);
        assertThat(byName.path("customerId").asLong()).as("case, spaces and punctuation ignored").isEqualTo(gupta.getId());
        assertThat(byName.path("matchedBy").asString()).isEqualTo("NAME");
        assertThat(byName.path("amount").decimalValue()).isEqualByComparingTo("7500");
        assertThat(byName.path("date").asString()).as("written day first").isEqualTo(d.toString());

        JsonNode close = lines.get(2);
        assertThat(close.path("customerId").isNull()).as("a close spelling is never picked").isTrue();
        assertThat(close.path("suggestions").get(0).path("id").asLong()).isEqualTo(ramesh.getId());

        JsonNode unreadable = lines.get(3);
        assertThat(unreadable.path("readable").asBoolean()).isFalse();
        assertThat(unreadable.path("text").asString()).isEqualTo("Gup.. ?? 4,5?0");
        assertThat(unreadable.path("customerId").isNull()).isTrue();

        JsonNode hindi = lines.get(4);
        assertThat(hindi.path("name").asString()).isEqualTo("रमेश प्रोविजन स्टोर");
        // Decided 27 Oct 2026 (small check 5): its English reading is exactly the customer's name, so it's them.
        assertThat(hindi.path("customerId").asLong()).as("the English reading is exactly the customer's name").isEqualTo(ramesh.getId());
        assertThat(hindi.path("matchedBy").asString()).isEqualTo("NAME");

        JsonNode otherMobile = lines.get(5);
        assertThat(otherMobile.path("customerId").isNull()).as("a written mobile no customer has: not matched on the name").isTrue();
        assertThat(otherMobile.path("suggestions").get(0).path("id").asLong()).isEqualTo(gupta.getId());

        assertThat(openingDues(firmA)).as("reading saves nothing").isZero();
        assertThat(customerDue(sharma.getId())).isEqualByComparingTo("0");
    }

    @Test
    void savingRaisesTheDues_isNoSale_andTheSameBillsAgainAddNothing() throws Exception {
        LocalDate d1 = today.minusDays(55), d2 = today.minusDays(42);
        JsonNode first = save(List.of(
                due(sharma.getId(), "112", d1, 6000, "PHOTO"),
                due(sharma.getId(), "140", d2, 7500, "PHOTO"),
                due(gupta.getId(), "77", null, 9800, "PHOTO"),
                due(gupta.getId(), null, null, 1250, "TYPED"),
                due(gupta.getId(), null, null, 1250, "TYPED"),          // two bills of one amount with no number: both
                due(sharma.getId(), "140", d2, 7500, "PHOTO")));        // bill 140 on a second photo: once
        assertThat(first.path("added").asInt()).isEqualTo(5);
        assertThat(first.path("alreadyThere")).hasSize(1);
        assertThat(first.path("amount").decimalValue()).isEqualByComparingTo("25800");
        assertThat(customerDue(sharma.getId())).isEqualByComparingTo("13500");
        assertThat(customerDue(gupta.getId())).isEqualByComparingTo("12300");
        Map<Long, JsonNode> updated = new HashMap<>();
        for (JsonNode u : first.path("customers")) updated.put(u.path("id").asLong(), u);
        assertThat(updated.get(sharma.getId()).path("bills").asInt()).isEqualTo(2);
        assertThat(updated.get(gupta.getId()).path("amount").decimalValue()).isEqualByComparingTo("12300");
        assertThat(jdbc.queryForObject("SELECT source FROM customer_opening_dues WHERE customer_id = ? AND amount = 1250 LIMIT 1",
                String.class, gupta.getId())).isEqualTo("TYPED");
        // Munim numbers each one by its date (none: today), in the order of the lines; the number
        // on the paper is kept beside it.
        assertThat(duesOf(sharma)).containsExactly(od(d1, 1) + " 112 " + d1 + " 6000", od(d2, 1) + " 140 " + d2 + " 7500");
        assertThat(duesOf(gupta)).containsExactly(od(today, 1) + " 77 null 9800", od(today, 2) + " null null 1250",
                od(today, 3) + " null null 1250");
        assertThat(updated.get(gupta.getId()).path("numbers")).extracting(JsonNode::asString)
                .containsExactly(od(today, 1), od(today, 2), od(today, 3));
        JsonNode repeat = first.path("alreadyThere").get(0);
        assertThat(repeat.path("writtenRef").asString()).isEqualTo("140");
        assertThat(repeat.path("reference").asString()).as("the one already in Munim").isEqualTo(od(d2, 1));
        // Not a sale: no bill, no payment, no bill number used.
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM bills WHERE shop_id = ?", Integer.class, firmA.getId())).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM bill_sequences WHERE shop_id = ?", Integer.class, firmA.getId())).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM customer_payments cp JOIN customers c ON c.id = cp.customer_id"
                + " WHERE c.shop_id = ?", Integer.class, firmA.getId())).isZero();
        assertThat(jdbc.queryForObject("SELECT details FROM audit_log WHERE shop_id = ? AND action = 'CUSTOMER_DUES_IMPORTED'"
                + " ORDER BY id DESC LIMIT 1", String.class, firmA.getId())).isEqualTo("5 bills · 2 customers · Rs 25,800 · 1 already there");

        // The same bills again (one written "#112" with no date), and one new: only the new one goes in.
        JsonNode again = save(List.of(
                due(sharma.getId(), "#112", null, 6000, "PHOTO"),
                due(sharma.getId(), "140", d2, 7500, "PHOTO"),
                due(gupta.getId(), "77", null, 9800, "PHOTO"),
                due(gupta.getId(), null, null, 1250, "TYPED"),
                due(gupta.getId(), null, null, 1250, "TYPED"),
                due(gupta.getId(), "78", today.minusDays(3), 500, "PHOTO")));
        assertThat(again.path("added").asInt()).isEqualTo(1);
        assertThat(again.path("alreadyThere")).hasSize(5);
        assertThat(again.path("alreadyThere").get(0).path("customerName").asString()).isEqualTo("Sharma Kirana Store");
        assertThat(customerDue(sharma.getId())).isEqualByComparingTo("13500");
        assertThat(customerDue(gupta.getId())).isEqualByComparingTo("12800");
        // Same bill number and amount on another date is another bill.
        assertThat(save(List.of(due(sharma.getId(), "112", d2, 6000, "PHOTO"))).path("added").asInt()).isEqualTo(1);

        // Reading the photo again marks the line as already in Munim, as which opening due.
        modelSays(answer(line("Sharma Kirana", "Sharma Kirana", "9876500001", "140", d2.toString(), "", 7500, true, null)));
        JsonNode read = body(read(owner, firmA, photo("again.jpg")));
        assertThat(read.path("lines").get(0).path("alreadyThere").asBoolean()).isTrue();
        assertThat(read.path("lines").get(0).path("alreadyAs").asString()).isEqualTo(od(d2, 1));
    }

    /**
     * Decided 28 Oct 2026: with no number written, a line is already in Munim when an opening due
     * of the customer with no written number either has the same amount and the same date, or is
     * undated like the line. A written number never matches a line without one. Two such lines on
     * one photo are still two bills, and the same photo read and saved again adds neither twice.
     */
    @Test
    void withNoWrittenNumber_theSameDateOrBothUndated_isAlreadyThere_andTheSamePhotoTwiceAddsNothing() throws Exception {
        LocalDate d = today.minusDays(9);
        JsonNode first = save(List.of(
                due(sharma.getId(), null, d, 500, "PHOTO"),
                due(sharma.getId(), null, null, 700, "PHOTO"),
                due(sharma.getId(), "9", d, 800, "PHOTO")));
        assertThat(first.path("added").asInt()).isEqualTo(3);

        JsonNode again = save(List.of(
                due(sharma.getId(), null, d, 500, "TYPED"),               // the same date: already there
                due(sharma.getId(), null, null, 700, "PHOTO"),            // both undated: already there
                due(sharma.getId(), null, null, 500, "PHOTO"),            // undated, the one in Munim is dated: new
                due(sharma.getId(), null, d.minusDays(1), 700, "PHOTO"),  // dated, the one in Munim isn't: new
                due(sharma.getId(), null, d.minusDays(2), 500, "PHOTO"),  // another date: new
                due(sharma.getId(), null, d, 800, "PHOTO"),               // the one in Munim has a number written: new
                due(sharma.getId(), "10", null, 700, "PHOTO")));          // a number written, the one in Munim has none: new
        assertThat(again.path("added").asInt()).isEqualTo(5);
        assertThat(again.path("alreadyThere")).extracting(a -> a.path("reference").asString() + " " + a.path("writtenRef").isNull())
                .containsExactly(od(d, 1) + " true", od(today, 1) + " true");
        assertThat(customerDue(sharma.getId())).isEqualByComparingTo(String.valueOf(500 + 700 + 800 + 500 + 700 + 500 + 800 + 700));

        // One photo with two bills of Rs 450 for Gupta, no number and no date: two bills, and
        // reading and saving the same photo again adds neither twice.
        String page = answer(
                line("Gupta General Store", "Gupta General Store", "", "", "", "", 450, true, null),
                line("Gupta General Store", "Gupta General Store", "", "", "", "", 450, true, null));
        modelSays(page, page);
        JsonNode lines = body(read(owner, firmA, photo("gupta.jpg"))).path("lines");
        assertThat(lines).extracting(l -> l.path("alreadyThere").asBoolean()).containsExactly(false, false);
        assertThat(save(List.of(due(gupta.getId(), null, null, 450, "PHOTO"), due(gupta.getId(), null, null, 450, "PHOTO")))
                .path("added").asInt()).isEqualTo(2);
        JsonNode reread = body(read(owner, firmA, photo("gupta.jpg"))).path("lines");
        assertThat(reread).extracting(l -> l.path("alreadyThere").asBoolean() + " " + l.path("alreadyAs").asString())
                .containsExactly("true " + od(today, 4), "true " + od(today, 5));
        JsonNode twice = save(List.of(due(gupta.getId(), null, null, 450, "PHOTO"), due(gupta.getId(), null, null, 450, "PHOTO")));
        assertThat(twice.path("added").asInt()).isZero();
        assertThat(twice.path("alreadyThere")).hasSize(2);
        assertThat(customerDue(gupta.getId())).isEqualByComparingTo("900");
    }

    /**
     * Small check 5 (27 Oct 2026): a name read in Hindi is the customer when any spelling of it is
     * exactly the customer's name: its English reading, or the Hindi in English letters (either
     * way round). Close spellings are still only suggested. Bill numbers come back as Hindi digits
     * ("१४२") or with a word in front ("Bill 142", "no. 142"): kept as 0-9, and the same bill to
     * "Already in Munim".
     */
    @Test
    void hindiNames_matchByEverySpelling_andBillNumbersIgnoreHindiDigitsAndPrefixes() throws Exception {
        Customer mausam = customers.save(Customer.builder().name("Mausam Mitra").shop(firmA).build());
        Customer sooji = customers.save(Customer.builder().name("सूजी मित्र").shop(firmA).build());
        LocalDate d = today.minusDays(20);
        modelSays(answer(
                line("शर्मा किराना स्टोर", "Sharma Kirana Store", "", "१४२", d.toString(), "", 6500, true, null),
                line("मौसम मित्र", null, "", "", "", "", 700, true, null),                 // no English reading given
                line("Sooji Mitra", "Sooji Mitra", "", "", "", "", 800, true, null),       // the customer is in Hindi
                line("गुप्ता जनरल", "Gupta General", "", "Bill 88", "", "", 1150, true, null)));
        JsonNode lines = body(read(owner, firmA, photo("hindi.jpg"))).path("lines");
        assertThat(lines.get(0).path("customerId").asLong()).as("English reading = the customer's name").isEqualTo(sharma.getId());
        assertThat(lines.get(0).path("writtenRef").asString()).as("Hindi digits as 0-9").isEqualTo("142");
        assertThat(lines.get(1).path("customerId").asLong()).as("the Hindi in English letters").isEqualTo(mausam.getId());
        assertThat(lines.get(2).path("customerId").asLong()).as("the customer's Hindi name in English letters").isEqualTo(sooji.getId());
        assertThat(lines.get(3).path("customerId").isNull()).as("a close spelling is never picked").isTrue();
        assertThat(lines.get(3).path("suggestions").get(0).path("id").asLong()).isEqualTo(gupta.getId());

        JsonNode first = save(List.of(due(sharma.getId(), "१४२", d, 6500, "PHOTO"), due(gupta.getId(), "Bill 88", null, 1150, "PHOTO")));
        assertThat(first.path("added").asInt()).isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT written_ref FROM customer_opening_dues WHERE customer_id = ?", String.class, sharma.getId()))
                .as("kept with 0-9").isEqualTo("142");
        assertThat(jdbc.queryForObject("SELECT reference FROM customer_opening_dues WHERE customer_id = ?", String.class, sharma.getId()))
                .as("Munim's number").isEqualTo(od(d, 1));
        // The same bills, written another way: already there.
        JsonNode again = save(List.of(due(sharma.getId(), "Bill No. 142", d, 6500, "PHOTO"), due(gupta.getId(), "बिल नं. ८८", null, 1150, "PHOTO")));
        assertThat(again.path("added").asInt()).isZero();
        assertThat(again.path("alreadyThere")).hasSize(2);
        modelSays(answer(line("Sharma Kirana Store", "Sharma Kirana Store", "", "no. 142", d.toString(), "", 6500, true, null)));
        assertThat(body(read(owner, firmA, photo("again.jpg"))).path("lines").get(0).path("alreadyThere").asBoolean())
                .as("\"no. 142\" is bill 142, already in Munim").isTrue();
        // A series letter is part of the number: B-142 is another bill.
        assertThat(save(List.of(due(sharma.getId(), "B-142", d, 6500, "PHOTO"))).path("added").asInt()).isEqualTo(1);
    }

    @Test
    void wrongLines_areRefusedWithTheReason_andNothingIsSaved() throws Exception {
        MvcResult future = call(owner, firmA, post("/api/v1/customers/opening-dues"),
                Map.of("lines", List.of(due(sharma.getId(), "1", today.minusDays(1), 100, "PHOTO"),
                        due(sharma.getId(), "2", today.plusDays(2), 100, "PHOTO"))));
        assertStatus(future, 400);
        assertThat(body(future).path("error").asString()).contains("is in the future");
        MvcResult huge = call(owner, firmA, post("/api/v1/customers/opening-dues"),
                Map.of("lines", List.of(due(sharma.getId(), "1", null, 200_000_000L, "PHOTO"))));
        assertStatus(huge, 400);
        MvcResult zero = call(owner, firmA, post("/api/v1/customers/opening-dues"),
                Map.of("lines", List.of(due(sharma.getId(), "1", null, 0, "PHOTO"))));
        assertStatus(zero, 400);
        assertThat(openingDues(firmA)).isZero();
        assertThat(customerDue(sharma.getId())).isEqualByComparingTo("0");
    }

    @Test
    void otherFirmsCustomers_areNeverMatchedOrTouched_andOnlyCustomerManagersMayImport() throws Exception {
        // Firm B's customer has mobile 9876500009: read in firm A, it matches nobody.
        modelSays(answer(line("Sharma Kirana Store", "Sharma Kirana Store", "9876500009", "1", "", "", 100, true, null)));
        JsonNode line = body(read(owner, firmA, photo("p.jpg"))).path("lines").get(0);
        assertThat(line.path("customerId").isNull()).isTrue();
        for (JsonNode s : line.path("suggestions")) assertThat(s.path("id").asLong()).isNotEqualTo(customerB.getId());

        // Saving firm B's customer from firm A, or listing their dues: not found.
        MvcResult cross = call(owner, firmA, post("/api/v1/customers/opening-dues"),
                Map.of("lines", List.of(due(sharma.getId(), "1", null, 100, "PHOTO"), due(customerB.getId(), "2", null, 100, "PHOTO"))));
        assertStatus(cross, 404);
        assertThat(openingDues(firmA)).isZero();
        assertThat(openingDues(firmB)).isZero();
        assertThat(call(owner, firmA, GET("/api/v1/customers/" + customerB.getId() + "/opening-dues")).getResponse().getStatus()).isEqualTo(404);
        assertThat(call(owner, firmA, GET("/api/v1/customers/" + customerB.getId() + "/open-dues")).getResponse().getStatus()).isEqualTo(404);

        // A cashier sees customers but doesn't manage them: no reading photos, no saving.
        assertThat(read(cashier, firmA, photo("p.jpg")).getResponse().getStatus()).isEqualTo(403);
        assertStatus(call(cashier, firmA, post("/api/v1/customers/opening-dues"),
                Map.of("lines", List.of(due(sharma.getId(), "1", null, 100, "PHOTO")))), 403);
        assertThat(openingDues(firmA)).isZero();
        // M is a Manager in firm B (manages customers there), a Cashier in A.
        assertStatus(call(mixed, firmB, post("/api/v1/customers/opening-dues"),
                Map.of("lines", List.of(due(customerB.getId(), "1", null, 100, "PHOTO")))), 201);
        assertThat(call(mixed, firmB, GET("/api/v1/customers/" + customerB.getId() + "/opening-dues"))
                .getResponse().getStatus()).isEqualTo(200);
        assertThat(customerDue(customerB.getId())).isEqualByComparingTo("100");
    }

    @Test
    void manyPhotos_areRefused_andAnEmptyAnswerIsNoLines() throws Exception {
        List<MockMultipartFile> eleven = new ArrayList<>();
        for (int i = 0; i < 11; i++) eleven.add(photo("p" + i + ".jpg"));
        MvcResult tooMany = read(owner, firmA, eleven.toArray(MockMultipartFile[]::new));
        assertStatus(tooMany, 400);
        assertThat(body(tooMany).path("error").asString()).contains("at most 10 photos");

        modelSays("```json\n[]\n```");
        JsonNode none = body(read(owner, firmA, photo("blank.jpg")));
        assertThat(none.path("photos").get(0).path("lines").asInt()).isZero();
        assertThat(none.path("lines")).isEmpty();
    }
}
