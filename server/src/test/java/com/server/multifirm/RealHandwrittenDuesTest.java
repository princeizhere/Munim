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
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;

/**
 * Import Dues with real photos (30 Oct 2026): nine real, openly licensed photos of Indian account
 * papers (a receipt, two hundis, a 1940s challan, two bahi pages in Landa script, a Hindi sheet of
 * names with amounts in Hindi digits and its table alone, a money order acknowledgement) were read
 * by the live OpenAI vision model at reasoning effort low. Its answers are replayed here
 * (resources dues-photos/real/recorded/, no live calls), anonymised: names, amounts, dates and
 * numbers are made up or shifted; the photos and their sources aren't included.
 * <ul>
 *   <li>no line is matched to the wrong customer; receipts, a paid hundi, a money order and pages in
 *       a script nobody reads give nothing; an unreadable Urdu name stays unreadable, nobody's;</li>
 *   <li>a page of names with amounts is read as dues even when it doesn't say so (the prompt's
 *       rule since 30 Oct 2026; before it, the model left the page out), its Hindi digits right and
 *       its totals left out;</li>
 *   <li>a name written with "ji" ("जीवनलालजी पिपलकोटी देवपुरा") suggests the customer (Jivanlal
 *       Pipalkothi), never picks one: "ji" makes no two names the same;</li>
 *   <li>six real handwritten Hindi registers that owe nothing (31 Oct 2026, dues-photos/real-hindi/)
 *       bring in nothing: no samvat year, date or page number becomes a due.</li>
 * </ul>
 */
class RealHandwrittenDuesTest extends VerifyFixtures {

    private static final String DIR = "dues-photos/real/";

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

    private JsonNode page(String id) {
        for (JsonNode p : truth.path("pages")) if (p.path("id").asString().equals(id)) return p;
        throw new AssertionError("no page " + id);
    }

    /** The page's due rows, in the order written. */
    private List<JsonNode> dues(String id) {
        List<JsonNode> out = new ArrayList<>();
        for (JsonNode row : page(id).path("lines")) if (row.path("kind").asString().equals("due")) out.add(row.path("expect"));
        return out;
    }

    private static List<String> suggested(JsonNode line) {
        List<String> out = new ArrayList<>();
        for (JsonNode s : line.path("suggestions")) out.add(s.path("name").asString());
        return out;
    }

    @Test
    void realPapers_noWrongCustomer_paidPapersAndScriptsNobodyReadsGiveNothing() throws Exception {
        for (JsonNode p : truth.path("pages")) {
            String id = p.path("id").asString();
            Set<String> theirs = new HashSet<>();
            for (JsonNode e : dues(id)) if (!e.path("customer").isNull()) theirs.add(e.path("customer").asString());
            for (JsonNode l : readPage(recorded(id))) {
                if (l.path("customerId").isNull()) continue;
                assertThat(theirs).as("%s: \"%s\" matched to %s", id, l.path("text").asString(), l.path("customerName").asString())
                        .contains(l.path("customerName").asString());
            }
        }
        // "Received with thanks", a hundi stamped "received payment", a money order acknowledgement,
        // and two bahi pages in a Landa shorthand: nothing to import, and nothing made up.
        for (String id : List.of("r1-receipt", "r4-hundi-paid", "r8-money-order", "r5-bahi-landa-a", "r6-bahi-landa-b")) {
            assertThat(readPage(recorded(id))).as(id).isEmpty();
        }

        // The 1951 hundi: the one who owes (not the payee), by name; its date older than Munim
        // takes, so none, with the date as written kept.
        JsonNode hundi = readPage(recorded("r2-hundi"));
        assertThat(hundi).hasSize(1);
        JsonNode h = hundi.get(0);
        assertThat(h.path("customerId").asLong()).isEqualTo(byName.get("Kishorilal Premchand & Co.").getId());
        assertThat(h.path("matchedBy").asString()).isEqualTo("NAME");
        assertThat(h.path("amount").decimalValue()).isEqualByComparingTo("2650");
        assertThat(h.path("writtenRef").asString()).isEqualTo("1087");
        assertThat(h.path("date").isNull()).as("14-5-1951 is before 1990").isTrue();
        assertThat(h.path("dateText").asString()).isEqualTo("14-5-1951");

        // A 1940s challan with the customer's name in Urdu and "34/1/" for the total: one line,
        // unreadable, no amount guessed, nobody's.
        JsonNode challan = readPage(recorded("r3-challan"));
        assertThat(challan).hasSize(1);
        assertThat(challan.get(0).path("readable").asBoolean()).isFalse();
        assertThat(challan.get(0).path("amount").isNull()).isTrue();
        assertThat(challan.get(0).path("customerId").isNull()).isTrue();
        assertThat(challan.get(0).path("text").asString()).contains("34/");
    }

    @Test
    void aListOfNamesWithAmounts_isReadAsDues_evenWithNoHeading_hindiDigitsRight_totalsLeftOut() throws Exception {
        // With the earlier prompt the model left the whole page out: nothing on it says "owed".
        assertThat(readPage(recorded("r7-names-list.first-prompt"))).isEmpty();
        assertThat(new ClassPathResource("prompts/dues-photo-prompt.txt").getContentAsString(StandardCharsets.UTF_8))
                .contains("A page or list of names with amounts is their dues even when nothing on it says so");

        Map<String, Integer> amountsRight = new HashMap<>();
        for (String id : List.of("r7-names-list", "r7b-names-table")) {
            JsonNode lines = readPage(recorded(id));
            List<JsonNode> rows = dues(id);
            assertThat(lines).as(id).hasSize(rows.size());
            int right = 0;
            for (int i = 0; i < rows.size(); i++) {
                JsonNode l = lines.get(i);
                assertThat(l.path("readable").asBoolean()).isTrue();
                if (l.path("amount").decimalValue().compareTo(rows.get(i).path("amount").decimalValue()) == 0) right++;
            }
            amountsRight.put(id, right);
            // The table's total (३८३) and the page's subtotals and grand total never come in.
            assertThat(lines).extracting(l -> l.path("amount").decimalValue().stripTrailingZeros().toPlainString())
                    .doesNotContain("383", "492", "12360");
        }
        assertThat(amountsRight.get("r7-names-list")).as("of 15, the whole page").isEqualTo(15);
        assertThat(amountsRight.get("r7b-names-table")).as("of 15, the table alone: ५१ read as ५४").isEqualTo(14);
    }

    @Test
    void namesWrittenWithJi_suggestTheCustomer_neverPickIt() throws Exception {
        for (String id : List.of("r7-names-list", "r7b-names-table")) {
            JsonNode lines = readPage(recorded(id));
            List<JsonNode> rows = dues(id);
            int suggested = 0, missed = 0;
            for (int i = 0; i < rows.size(); i++) {
                JsonNode l = lines.get(i);
                assertThat(l.path("customerId").isNull()).as("%s: \"%s\" is a close spelling only", id, l.path("name").asString()).isTrue();
                if (rows.get(i).path("customer").isNull()) continue;
                if (suggested(l).contains(rows.get(i).path("customer").asString())) suggested++;
                else missed++;
            }
            // Of the 9 names on the page that are customers. r7: "पानमचंदजी" for पूनमचंदजी is too far.
            assertThat(missed).as(id + ": customers neither matched nor suggested").isEqualTo(id.startsWith("r7-") ? 1 : 0);
            assertThat(suggested).isEqualTo(9 - missed);
        }

        JsonNode page = readPage(recorded("r7-names-list"));
        assertThat(page.get(1).path("name").asString()).isEqualTo("हरिलालजी बिलौदा स्टेशन");
        assertThat(suggested(page.get(1))).as("none before 30 Oct 2026").contains("Harilal Bilodia");
        assertThat(page.get(11).path("nameInEnglish").asString()).isEqualTo("Jivanlalji Pipalkoti Devpura");
        assertThat(suggested(page.get(11))).first().isEqualTo("Jivanlal Pipalkothi");
        assertThat(suggested(page.get(12))).first().isEqualTo("Jivanlal Phoolbagh");

        JsonNode table = readPage(recorded("r7b-names-table"));
        assertThat(table.get(11).path("nameInEnglish").asString()).isEqualTo("Jivanlalji Bimalkothi Devpura");
        assertThat(suggested(table.get(11))).as("none before 30 Oct 2026").contains("Jivanlal Pipalkothi");
        assertThat(table.get(5).path("nameInEnglish").asString()).isEqualTo("Poonamchandji Sethiji Shivgarh");
        assertThat(suggested(table.get(5))).contains("Poonamchand Somani");
    }

    @Test
    void ji_neverMakesTwoNamesTheSame() throws Exception {
        Customer bala = customers.save(Customer.builder().name("Bala Traders").city("Indore").shop(firmA).build());
        Customer balaji = customers.save(Customer.builder().name("Balaji Traders").city("Indore").shop(firmA).build());
        JsonNode lines = readPage("[" + String.join(",",
                line("Balaji Traders", 500, "Balaji Traders 500/-"),
                line("Bala Traders", 700, "Bala Traders 700/-"),
                line("Balaji Stores", 900, "Balaji Stores 900/-")) + "]");
        assertThat(lines.get(0).path("customerId").asLong()).isEqualTo(balaji.getId());
        assertThat(lines.get(1).path("customerId").asLong()).isEqualTo(bala.getId());
        assertThat(lines.get(2).path("customerId").isNull()).as("no customer is Balaji Stores").isTrue();
        assertThat(suggested(lines.get(2))).contains("Balaji Traders");
    }

    /**
     * Six real handwritten Devanagari registers that owe nothing (31 Oct 2026; resources
     * dues-photos/real-hindi/, anonymised): three family bahi pages with a samvat year or date in
     * Hindi digits, a ruled register of song titles with page numbers, the same without its heading,
     * and a page of worked sums from a Mahajani arithmetic book. No openly licensed photo of a real
     * handwritten Hindi udhaar page could be found. The live model answered [] for each (twice for
     * three of them), even with customers named like words on the pages ("Kasera", "Ramdev Ji"), so
     * no year or page number came in as a due.
     */
    @Test
    void realHindiRegistersThatOweNothing_bringInNothing() throws Exception {
        String dir = "dues-photos/real-hindi/";
        JsonNode hindi = json.readTree(new ClassPathResource(dir + "ground-truth.json").getInputStream());
        for (JsonNode c : hindi.path("customers")) {
            String phone = c.path("phone").isNull() ? null : c.path("phone").asString();
            customers.save(Customer.builder().name(c.path("name").asString()).phone(phone).city("Indore").shop(firmA).build());
        }
        for (JsonNode p : hindi.path("pages")) {
            String id = p.path("id").asString();
            String answer = new ClassPathResource(dir + "recorded/" + id + ".json").getContentAsString(StandardCharsets.UTF_8);
            assertThat(readPage(answer)).as(id).isEmpty();
        }
    }

    private static String line(String name, long amount, String text) {
        return "{\"name\":\"" + name + "\",\"name_english\":null,\"mobile\":null,\"reference\":null,\"date\":null,"
                + "\"date_text\":null,\"amount\":" + amount + ",\"readable\":true,\"text\":\"" + text + "\"}";
    }
}
