package com.server.multifirm;

import tools.jackson.databind.JsonNode;
import com.server.config.OpeningDueRenumbering;
import com.server.model.Customer;
import com.server.model.Shop;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.MvcResult;

import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * Older opening dues get Munim's numbers (the owner, 30 Oct 2026: "It should not take the bill
 * number written on the paper. It should create a new bill number with our formula, so that we
 * always have the same bill number format"). Opening dues saved before 28 Oct 2026 kept the
 * paper's number as theirs; at startup, once, each gets OD-{its date, or the day it was saved in
 * India}-{counter} from the same counter as new ones (OpeningDueRenumbering), in the order they
 * were saved, the paper's number kept in written_ref. A second run changes nothing; each firm
 * counts its own and gets one entry in its activity log.
 */
class OpeningDueRenumberTest extends VerifyFixtures {

    @Autowired private OpeningDueRenumbering renumbering;

    private static final DateTimeFormatter DMY = DateTimeFormatter.ofPattern("dd-MM-yy");
    private final LocalDate today = LocalDate.now();

    private static String od(LocalDate day, int n) {
        return "OD-" + day.format(DMY) + "-" + String.format("%04d", n);
    }

    /**
     * An opening due as saved before 28 Oct 2026: the paper's number as its number. {@code copied}:
     * as after the 28 Oct copy to written_ref (data.sql); otherwise written_ref is still empty.
     */
    private long old(Shop firm, Customer c, String reference, boolean copied, LocalDate date, long amount, Instant savedAt) {
        long id = jdbc.queryForObject("""
                INSERT INTO customer_opening_dues (shop_id, customer_id, reference, written_ref, bill_date, amount, due_amount,
                                                   source, created_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, 'PHOTO', ?) RETURNING id""", Long.class,
                firm.getId(), c.getId(), reference, copied ? reference : null,
                date != null ? java.sql.Date.valueOf(date) : null, amount, amount, OffsetDateTime.ofInstant(savedAt, ZoneOffset.UTC));
        jdbc.update("UPDATE customers SET total_due = total_due + ? WHERE id = ?", amount, c.getId());
        return id;
    }

    private long old(Shop firm, Customer c, String reference, LocalDate date, long amount) {
        return old(firm, c, reference, true, date, amount, Instant.now().minusSeconds(3 * 86400));
    }

    /** As on a start before the marker is written. */
    private int renumber() {
        jdbc.update("DELETE FROM app_migrations WHERE name = 'opening_dues_renumbered'");
        return renumbering.renumber();
    }

    private Map<String, Object> row(long id) {
        return jdbc.queryForMap("SELECT reference, written_ref FROM customer_opening_dues WHERE id = ?", id);
    }

    private List<Map<String, Object>> rows(Shop... firms) {
        StringBuilder in = new StringBuilder();
        for (Shop f : firms) in.append(in.isEmpty() ? "" : ",").append(f.getId());
        return jdbc.queryForList("SELECT id, reference, written_ref, bill_date, amount, due_amount FROM customer_opening_dues"
                + " WHERE shop_id IN (" + in + ") ORDER BY id");
    }

    private Integer counter(Shop firm, LocalDate day) {
        List<Integer> v = jdbc.queryForList("SELECT last_value FROM opening_due_sequences WHERE shop_id = ? AND seq_date = ?",
                Integer.class, firm.getId(), java.sql.Date.valueOf(day));
        return v.isEmpty() ? null : v.get(0);
    }

    private List<Map<String, Object>> logged(Shop firm) {
        return jdbc.queryForList("SELECT user_id, actor_name, area, entity_type, entity_id, details FROM audit_log"
                + " WHERE shop_id = ? AND action = 'OPENING_DUES_RENUMBERED'", firm.getId());
    }

    private static Map<String, Object> line(long customerId, String written, LocalDate date, long amount) {
        Map<String, Object> m = new HashMap<>();
        m.put("customerId", customerId);
        m.put("writtenRef", written);
        m.put("billDate", date != null ? date.toString() : null);
        m.put("amount", amount);
        m.put("source", "PHOTO");
        return m;
    }

    /** Import Dues saving one line, as the firm's owner (P for firm C, O for the others). */
    private JsonNode save(Shop firm, Map<String, Object> line) throws Exception {
        MvcResult r = call(firm == firmC ? otherOwner : owner, firm, post("/api/v1/customers/opening-dues"),
                Map.of("lines", List.of(line)));
        assertStatus(r, 201);
        return body(r);
    }

    @Test
    void anOldDue_getsMunimsNumberOfItsDate_keepsThePapersNumber_andTheDayGoesOnWithoutAClash() throws Exception {
        LocalDate d = today.minusDays(30);
        // Two saved before 28 Oct: "142" not copied to written_ref yet, "Bill 88" copied. Then one saved
        // since, for the same day: it took the day's first number.
        long paper142 = old(firmA, customerA, "142", false, d, 500, Instant.now().minusSeconds(5 * 86400));
        long bill88 = old(firmA, customerA, "Bill 88", d, 800);
        save(firmA, line(customerA.getId(), "300", d, 300));
        assertThat(customerDue(customerA.getId())).isEqualByComparingTo("1600");

        assertThat(renumber()).isGreaterThanOrEqualTo(2);
        // The day's next numbers, in the order they were saved; the paper's number kept as the note.
        assertThat(row(paper142)).containsEntry("reference", od(d, 2)).containsEntry("written_ref", "142");
        assertThat(row(bill88)).containsEntry("reference", od(d, 3)).containsEntry("written_ref", "Bill 88");
        assertThat(counter(firmA, d)).isEqualTo(3);
        // The next one that day goes on from there: no number twice.
        save(firmA, line(customerA.getId(), null, d, 400));
        assertThat(rows(firmA)).extracting(r -> (String) r.get("reference"))
                .containsExactly(od(d, 2), od(d, 3), od(d, 1), od(d, 4));
        // Only the numbers change: no money moves.
        assertThat(customerDue(customerA.getId())).isEqualByComparingTo("2000");
        assertThat(jdbc.queryForObject("SELECT amount FROM customer_opening_dues WHERE id = ?", java.math.BigDecimal.class,
                paper142)).isEqualByComparingTo("500");

        // One entry in the firm's log, by Munim.
        assertThat(logged(firmA)).singleElement().satisfies(e -> {
            assertThat(e.get("user_id")).isNull();
            assertThat(e).containsEntry("actor_name", "Munim").containsEntry("area", "CUSTOMERS")
                    .containsEntry("entity_type", "SHOP").containsEntry("entity_id", firmA.getId())
                    .containsEntry("details", "Opening dues renumbered to Munim's format: 2");
        });

        // A second run changes nothing: with the marker it doesn't look, without it there's nothing left.
        List<Map<String, Object>> after = rows(firmA);
        assertThat(renumbering.renumber()).isZero();
        assertThat(renumber()).isZero();
        assertThat(rows(firmA)).isEqualTo(after);
        assertThat(counter(firmA, d)).isEqualTo(4);
        assertThat(logged(firmA)).hasSize(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM app_migrations WHERE name = 'opening_dues_renumbered'", Integer.class))
                .isEqualTo(1);
    }

    @Test
    void anUndatedOldDue_isNumberedForTheDayItWasSaved_inIndia_andOneWithNoNumberGetsOneToo() throws Exception {
        // Saved at 20:00 UTC on 20 Oct 2026: 01:30 on 21 Oct in India.
        long undated = old(firmA, customerA, "77", true, null, 700, Instant.parse("2026-10-20T20:00:00Z"));
        LocalDate d = LocalDate.of(2026, 9, 2);
        long noNumber = old(firmA, customerA, null, d, 900);

        renumber();
        assertThat(row(undated)).containsEntry("reference", od(LocalDate.of(2026, 10, 21), 1)).containsEntry("written_ref", "77");
        assertThat(row(noNumber)).containsEntry("reference", od(d, 1)).containsEntry("written_ref", null);
        // Undated, it still counts as the oldest: only its number changed, not its date.
        assertThat(jdbc.queryForObject("SELECT bill_date FROM customer_opening_dues WHERE id = ?", java.sql.Date.class, undated))
                .isNull();
    }

    @Test
    void alreadyInMunim_stillFindsTheRepeat_byItsWrittenNumber_andPaymentHistoryShowsBoth() throws Exception {
        LocalDate d = today.minusDays(40);
        long id = old(firmA, customerA, "142", d, 500);
        renumber();
        assertThat(row(id)).containsEntry("reference", od(d, 1));

        // The same paper bill imported again ("Bill 142"): already there, named by Munim's number.
        JsonNode again = save(firmA, line(customerA.getId(), "Bill 142", d, 500));
        assertThat(again.path("added").asInt()).isZero();
        assertThat(again.path("alreadyThere")).singleElement().satisfies(a -> {
            assertThat(a.path("reference").asString()).isEqualTo(od(d, 1));
            assertThat(a.path("writtenRef").asString()).isEqualTo("Bill 142");
        });
        assertThat(customerDue(customerA.getId())).isEqualByComparingTo("500");

        // Payment History: Munim's number, and the paper's beside it ("Written as 142").
        JsonNode list = body(call(owner, firmA, GET("/api/v1/customers/" + customerA.getId() + "/opening-dues")));
        assertThat(list).singleElement().satisfies(n -> {
            assertThat(n.path("reference").asString()).isEqualTo(od(d, 1));
            assertThat(n.path("writtenRef").asString()).isEqualTo("142");
        });
        // And the Record Payment list.
        JsonNode open = body(call(owner, firmA, GET("/api/v1/customers/" + customerA.getId() + "/open-dues")));
        assertThat(open).extracting(n -> n.path("reference").asString()).containsExactly(od(d, 1));
    }

    @Test
    void twoFirms_areNumberedSeparately_eachWithOneLogEntry() throws Exception {
        LocalDate d = today.minusDays(15);
        long a1 = old(firmA, customerA, "12", d, 100);
        long b1 = old(firmB, customerB, "12", d, 100);
        long a2 = old(firmA, customerA, "13", d, 200);
        Customer otherInC = newCustomer(firmC, "Untouched");
        save(firmC, line(otherInC.getId(), "5", d, 50));
        List<Map<String, Object>> firmCBefore = rows(firmC);

        renumber();
        assertThat(row(a1)).containsEntry("reference", od(d, 1));
        assertThat(row(a2)).containsEntry("reference", od(d, 2));
        assertThat(row(b1)).containsEntry("reference", od(d, 1));
        assertThat(counter(firmA, d)).isEqualTo(2);
        assertThat(counter(firmB, d)).isEqualTo(1);
        assertThat(logged(firmA)).extracting(e -> e.get("details")).containsExactly("Opening dues renumbered to Munim's format: 2");
        assertThat(logged(firmB)).extracting(e -> e.get("details")).containsExactly("Opening dues renumbered to Munim's format: 1");
        // A firm with only Munim's numbers is left as it was, with nothing in its log.
        assertThat(rows(firmC)).isEqualTo(firmCBefore);
        assertThat(logged(firmC)).isEmpty();
    }
}
