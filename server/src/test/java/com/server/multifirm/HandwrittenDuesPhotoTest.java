package com.server.multifirm;

import tools.jackson.databind.JsonNode;
import com.server.ai.VisionModel;
import com.server.model.Customer;
import com.server.service.DuesPhotoReader;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.ClassPathResource;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MvcResult;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * Import Dues with handwritten pages (30 Oct 2026). Six handwritten dues pages (register, बाकी
 * khata, one customer's khata, diary, Hindi digits in shadow, a Baki list; the pages and what each
 * line should come to are in resources dues-photos/handwritten/) were read by the live OpenAI
 * vision model; its answers are replayed here (recorded/), no live calls. With the firm's
 * customers matching about 70% of the names:
 * <ul>
 *   <li>no line is matched to the wrong customer, and nothing crossed out, ticked, paid or a total
 *       comes in as a due: a ticked line the model returned anyway ("7,140/- ✓") is kept, marked
 *       paid, for the owner to check (B-M9: it may be paid only in part), never ready to save;</li>
 *   <li>"Khandelwal And Sons" (खंडेलवाल एंड संस) is the customer Khandelwal &amp; Sons;</li>
 *   <li>the same page read again with a Hindi digit read another way (२२,००० then १२,०००) is
 *       already in Munim, not a second due.</li>
 * </ul>
 */
class HandwrittenDuesPhotoTest extends VerifyFixtures {

    private static final String DIR = "dues-photos/handwritten/";

    @Autowired private DuesPhotoReader reader;
    private final VisionModel vision = Mockito.mock(VisionModel.class);
    private Object realVision;
    private JsonNode truth;
    private final Map<String, Customer> byName = new HashMap<>();

    @BeforeEach
    void firmWithTheCustomers() throws Exception {
        realVision = ReflectionTestUtils.getField(reader, "vision");
        ReflectionTestUtils.setField(reader, "vision", vision);
        when(vision.configured()).thenReturn(true);
        truth = json.readTree(new ClassPathResource(DIR + "ground-truth.json").getInputStream());
        for (JsonNode c : truth.path("customers")) {
            String phone = c.path("phone").isNull() ? null : c.path("phone").asString();
            byName.put(c.path("name").asString(), customers.save(Customer.builder()
                    .name(c.path("name").asString()).phone(phone).city("Indore").shop(firmA).build()));
        }
    }

    @AfterEach
    void realVision() {
        ReflectionTestUtils.setField(reader, "vision", realVision);
    }

    private static String recorded(String name) throws Exception {
        return new ClassPathResource(DIR + "recorded/" + name + ".json").getContentAsString(StandardCharsets.UTF_8);
    }

    private JsonNode readPage(String answer) throws Exception {
        when(vision.read(any(), anyString(), anyString(), anyString(), anyInt(), any())).thenReturn(answer);
        MvcResult r = mvc.perform(multipart("/api/v1/customers/opening-dues/read")
                .file(new MockMultipartFile("photos", "page.jpg", "image/jpeg", new byte[]{(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, 1}))
                .cookie(cookie(owner)).header("X-Shop-Id", firmA.getId())).andReturn();
        assertStatus(r, 200);
        return body(r).path("lines");
    }

    private static String refKey(String ref) {
        if (ref == null) return "";
        String s = ref.replaceAll("(?i)^\\s*(bill|no\\.?|बिल|#)\\s*", "");
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (Character.isDigit(c)) out.append(Character.digit(c, 10));
            else if (Character.isLetter(c)) out.append(Character.toUpperCase(c));
        }
        return out.toString();
    }

    /** What the owner saves from the review: every line matched to a customer, as read, but those marked paid. */
    private List<Map<String, Object>> matched(JsonNode lines) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (JsonNode l : lines) {
            if (l.path("customerId").isNull() || l.path("markedPaid").asBoolean()) continue;
            Map<String, Object> m = new HashMap<>();
            m.put("customerId", l.path("customerId").asLong());
            m.put("writtenRef", l.path("writtenRef").isNull() ? null : l.path("writtenRef").asString());
            m.put("billDate", l.path("date").isNull() ? null : l.path("date").asString());
            m.put("amount", l.path("amount").decimalValue());
            m.put("source", "PHOTO");
            out.add(m);
        }
        return out;
    }

    private JsonNode save(List<Map<String, Object>> lines) throws Exception {
        MvcResult r = call(owner, firmA, post("/api/v1/customers/opening-dues"), Map.of("lines", lines));
        assertStatus(r, 201);
        return body(r);
    }

    @Test
    void recordedHandwrittenPages_noWrongMatch_nothingSkippedComesIn_andTickedLinesWaitForTheOwner() throws Exception {
        int right = 0, wrong = 0;
        for (JsonNode page : truth.path("pages")) {
            String id = page.path("id").asString();
            JsonNode lines = readPage(recorded(id));
            // The due rows by written number and by amount; the skipped rows by amount.
            Map<String, JsonNode> dueByRef = new HashMap<>(), dueByAmount = new HashMap<>();
            Set<String> expected = new HashSet<>();
            Set<Long> skippedAmounts = new HashSet<>();
            for (JsonNode row : page.path("lines")) {
                if (!row.path("kind").asString().equals("due")) {
                    skippedAmounts.add(row.path("amount").asLong());
                    continue;
                }
                JsonNode e = row.path("expect");
                if (!e.path("ref").isNull()) dueByRef.put(refKey(e.path("ref").asString()), e);
                dueByAmount.put(String.valueOf(e.path("amount").asLong()), e);
                if (!e.path("customer").isNull()) expected.add(e.path("customer").asString());
            }
            for (JsonNode l : lines) {
                long amount = l.path("amount").asLong();
                if (l.path("markedPaid").asBoolean()) continue; // waits for the owner's check (below)
                assertThat(skippedAmounts).as("%s: a crossed-out, ticked, paid or total line came in: %s", id, l.path("text").asString())
                        .doesNotContain(amount);
                if (l.path("customerId").isNull()) continue;
                JsonNode e = l.path("writtenRef").isNull() ? null : dueByRef.get(refKey(l.path("writtenRef").asString()));
                if (e == null) e = dueByAmount.get(String.valueOf(amount));
                String name = l.path("customerName").asString();
                boolean ok = e != null ? name.equals(e.path("customer").asString()) : expected.contains(name);
                if (ok) right++;
                else wrong++;
                assertThat(ok).as("%s: \"%s\" matched to %s", id, l.path("text").asString(), name).isTrue();
            }
            if (id.startsWith("p6")) {
                assertThat(lines).as("the ticked 7,140/- ✓ is kept for the owner to check").hasSize(9);
                assertThat(lines).filteredOn(l -> l.path("markedPaid").asBoolean())
                        .singleElement().satisfies(l -> assertThat(l.path("amount").asLong()).isEqualTo(7140L));
            } else {
                assertThat(lines).allSatisfy(l -> assertThat(l.path("markedPaid").asBoolean()).isFalse());
            }
            if (id.startsWith("p5")) {
                JsonNode khandelwal = lines.get(4);
                assertThat(khandelwal.path("nameInEnglish").asString()).isEqualTo("Khandelwal And Sons");
                assertThat(khandelwal.path("customerId").asLong()).as("\"and\" is \"&\"")
                        .isEqualTo(byName.get("Khandelwal & Sons").getId());
                assertThat(khandelwal.path("matchedBy").asString()).isEqualTo("NAME");
                assertThat(lines.get(0).path("customerId").isNull()).as("\"Sharma Ji\": two Sharmas, only suggested").isTrue();
                assertThat(lines.get(0).path("suggestions")).extracting(s -> s.path("name").asString())
                        .contains("Sharma Kirana", "Sharma Traders");
            }
        }
        assertThat(wrong).isZero();
        assertThat(right).as("lines matched to the right customer, of 51 dues").isGreaterThanOrEqualTo(35);
    }

    @Test
    void thePageReadAgain_withAHindiDigitReadAnotherWay_isAlreadyInMunim_notASecondDue() throws Exception {
        Customer bansal = byName.get("Bansal Brothers");
        JsonNode first = readPage(recorded("p5-hindi-digits-shadow"));
        JsonNode saved = save(matched(first));
        assertThat(saved.path("added").asInt()).isEqualTo(6);
        assertThat(customerDue(bansal.getId())).as("bill 204 read as २२,०००").isEqualByComparingTo("22000");

        // Read again: bill 204 is now १२,०००. Same customer, same written number, same date: that bill.
        JsonNode again = readPage(recorded("p5-hindi-digits-shadow.second"));
        JsonNode bill204 = again.get(1);
        assertThat(bill204.path("writtenRef").asString()).isEqualTo("204");
        assertThat(bill204.path("amount").decimalValue()).isEqualByComparingTo("12000");
        assertThat(bill204.path("alreadyThere").asBoolean()).isTrue();
        assertThat(bill204.path("alreadyAmount").decimalValue()).as("the amount in Munim").isEqualByComparingTo("22000");
        assertThat(again).filteredOn(l -> !l.path("customerId").isNull())
                .allSatisfy(l -> assertThat(l.path("alreadyThere").asBoolean()).isTrue());

        // Saving the second reading as it is adds nothing, and says what's in Munim.
        JsonNode resaved = save(matched(again));
        assertThat(resaved.path("added").asInt()).isZero();
        assertThat(resaved.path("alreadyThere")).filteredOn(a -> a.path("writtenRef").asString().equals("204"))
                .singleElement().satisfies(a -> assertThat(a.path("amount").decimalValue()).isEqualByComparingTo("22000"));
        assertThat(customerDue(bansal.getId())).isEqualByComparingTo("22000");

        // Bill 204 on another date is another bill; with no written number the amount still decides.
        String date = bill204.path("date").asString();
        String otherDay = java.time.LocalDate.parse(date).minusDays(30).toString();
        assertThat(save(List.of(Map.of("customerId", bansal.getId(), "writtenRef", "204", "billDate", otherDay,
                "amount", new BigDecimal("12000"), "source", "PHOTO"))).path("added").asInt()).isEqualTo(1);
        Map<String, Object> noNumber = new HashMap<>(Map.of("customerId", bansal.getId(), "billDate", date,
                "amount", new BigDecimal("22000"), "source", "TYPED"));
        noNumber.put("writtenRef", null);
        assertThat(save(List.of(noNumber)).path("added").asInt()).as("no number: not bill 204").isEqualTo(1);
        assertThat(save(List.of(noNumber)).path("added").asInt()).as("the same again: already there").isZero();
        noNumber.put("amount", new BigDecimal("500"));
        assertThat(save(List.of(noNumber)).path("added").asInt()).as("no number, another amount: another bill").isEqualTo(1);
    }

    /**
     * B-M9: a line the model reads as paid (a tick, "paid", "जमा") may still owe money ("5,000 −
     * 2,000 जमा = 3,000"). It is never dropped and never guessed: it comes back marked paid, as
     * read, for the owner to check. Only one that owes 0 or less is left out.
     */
    @Test
    void linesTheModelReadsAsPaid_areKeptMarkedPaid_unlessNothingIsOwed_wordsThatOnlyLookLikeItAreNot() {
        DuesPhotoReader plain = new DuesPhotoReader(mock(VisionModel.class));
        String answer = "[" + String.join(",",
                line("Dinesh Dairy", "7140", "19-10-2026 Dinesh Dairy B-62 7,140/- ✓"),
                line("दीपक स्टोर्स", "1100", "15-9-2026 दीपक स्टोर्स १,१००/- √ जमा"),
                line("Gopal Namkeen", "450", "Gopal Namkeen - 450 paid"),
                line("Ram Traders", "5000", "8-10-2026 Ram Traders Received 5,000/-"),
                line("Mohan Kirana", "3000", "Mohan Kirana 5,000 − 2,000 जमा = 3,000"),
                line("Hari Om Stores", "null", "Hari Om Stores 4,??0 − 4,??0 जमा"),
                line("Sita Stores", "0", "Sita Stores 1,200 − 1,200 जमा = 0"),
                line("Paidi Traders", "900", "Paidi Traders 900/-"),
                line("Jamal Stores", "800", "Jamal Stores 800="),
                line("जमाल स्टोर", "700", "जमाल स्टोर ७००")) + "]";
        List<DuesPhotoReader.Line> lines = plain.parse(answer);

        assertThat(lines).as("only the line that owes nothing is left out").extracting(DuesPhotoReader.Line::name)
                .containsExactly("Dinesh Dairy", "दीपक स्टोर्स", "Gopal Namkeen", "Ram Traders", "Mohan Kirana",
                        "Hari Om Stores", "Paidi Traders", "Jamal Stores", "जमाल स्टोर");
        assertThat(lines).extracting(DuesPhotoReader.Line::markedPaid)
                .containsExactly(true, true, true, true, true, true, false, false, false);
        DuesPhotoReader.Line partly = lines.get(4);
        assertThat(partly.amount()).as("what is still owed, as the model read it").isEqualByComparingTo("3000");
        assertThat(partly.readable()).isTrue();
        assertThat(partly.text()).contains("जमा");
        DuesPhotoReader.Line unclear = lines.get(5);
        assertThat(unclear.amount()).as("no amount made up").isNull();
        assertThat(unclear.readable()).isFalse();
    }

    /** B-M9 end to end: a line marked paid comes back marked, with its customer, never as a due to save by itself. */
    @Test
    void aPartlyPaidLine_comesBackMarkedPaid_withItsCustomer() throws Exception {
        Customer gupta = byName.get("Gupta General Store");
        JsonNode lines = readPage("[" + String.join(",",
                line("Gupta General Store", "3000", "Gupta General Store 5,000 − 2,000 जमा = 3,000"),
                line("Gupta General Store", "1250", "Gupta General Store 1,250/-")) + "]");
        assertThat(lines).hasSize(2);
        assertThat(lines.get(0).path("markedPaid").asBoolean()).isTrue();
        assertThat(lines.get(0).path("amount").decimalValue()).isEqualByComparingTo("3000");
        assertThat(lines.get(0).path("customerId").asLong()).isEqualTo(gupta.getId());
        assertThat(lines.get(1).path("markedPaid").asBoolean()).isFalse();
    }

    private static String line(String name, String amount, String text) {
        return "{\"name\":\"" + name + "\",\"name_english\":null,\"mobile\":null,\"reference\":null,\"date\":null,"
                + "\"date_text\":null,\"amount\":" + amount + ",\"readable\":" + !"null".equals(amount)
                + ",\"text\":\"" + text + "\"}";
    }
}
