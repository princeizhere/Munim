package com.server.multifirm;

import tools.jackson.databind.JsonNode;
import com.server.config.OpeningDueRenumbering;
import com.server.model.Customer;
import com.server.model.Shop;
import com.server.service.OpeningDueNumberGenerator;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.datasource.init.ScriptUtils;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import javax.sql.DataSource;
import java.sql.Connection;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.*;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

/**
 * Opening due numbers (decided 28 Oct 2026, the owner: "the user doesn't know what bill number to
 * add"). Nobody types a number in Import Dues any more: Munim numbers each opening due as it's
 * saved, in the bills' style with a series of its own, OD-{its date, or today}-{counter per firm
 * and day} (OpeningDueNumberGenerator). Numbers come in turn and never repeat, also when two saves
 * happen at once; bills keep their own numbers; a number sent by an older client is ignored on
 * save and edit; the number written on the paper stays a note; opening dues saved before get the
 * paper's number copied to that note, then a Munim number (decided 30 Oct 2026; the rest of that
 * in OpeningDueRenumberTest).
 */
class OpeningDueNumberTest extends VerifyFixtures {

    @Autowired private OpeningDueNumberGenerator generator;
    @Autowired private OpeningDueRenumbering renumbering;
    @Autowired private PlatformTransactionManager transactions;
    @Autowired private DataSource dataSource;

    private static final DateTimeFormatter DMY = DateTimeFormatter.ofPattern("dd-MM-yy");
    private final LocalDate today = LocalDate.now();

    private static String od(LocalDate day, int n) {
        return "OD-" + day.format(DMY) + "-" + String.format("%04d", n);
    }

    private static Map<String, Object> due(long customerId, String written, LocalDate date, long amount) {
        Map<String, Object> m = new HashMap<>();
        m.put("customerId", customerId);
        m.put("writtenRef", written);
        m.put("billDate", date != null ? date.toString() : null);
        m.put("amount", amount);
        m.put("source", "PHOTO");
        return m;
    }

    private JsonNode save(Shop firm, List<Map<String, Object>> lines) throws Exception {
        MvcResult r = call(owner, firm, post("/api/v1/customers/opening-dues"), Map.of("lines", lines));
        assertStatus(r, 201);
        return body(r);
    }

    /** The firm's opening-due numbers, in the order they were saved. */
    private List<String> numbers(Shop firm) {
        return jdbc.queryForList("SELECT reference FROM customer_opening_dues WHERE shop_id = ? ORDER BY id", String.class,
                firm.getId());
    }

    private long lastDueId(long customerId) {
        return jdbc.queryForObject("SELECT max(id) FROM customer_opening_dues WHERE customer_id = ?", Long.class, customerId);
    }

    @Test
    void eachOpeningDue_isNumberedByItsDate_inTurnPerFirm_andTheWrittenNumberIsANote() throws Exception {
        LocalDate d = today.minusDays(12);
        JsonNode first = save(firmA, List.of(
                due(customerA.getId(), null, null, 100),
                due(customerA.getId(), null, null, 200),
                due(customerA.getId(), null, d, 300),
                due(customerA.getId(), "142", null, 400)));
        // By its date, or today with none; the counter is per day, in the order of the lines.
        assertThat(numbers(firmA)).containsExactly(od(today, 1), od(today, 2), od(d, 1), od(today, 3));
        assertThat(first.path("customers").get(0).path("numbers")).extracting(JsonNode::asString)
                .containsExactly(od(today, 1), od(today, 2), od(d, 1), od(today, 3));

        // The next save goes on from there.
        save(firmA, List.of(due(customerA.getId(), null, null, 500), due(customerA.getId(), null, d, 600)));
        assertThat(numbers(firmA)).hasSize(6).doesNotHaveDuplicates().endsWith(od(today, 4), od(d, 2));

        // Another firm has its own series.
        save(firmB, List.of(due(customerB.getId(), null, null, 100)));
        assertThat(numbers(firmB)).containsExactly(od(today, 1));

        // The number on the paper is kept beside Munim's, never as it.
        JsonNode list = body(call(owner, firmA, GET("/api/v1/customers/" + customerA.getId() + "/opening-dues")));
        JsonNode written = null;
        for (JsonNode n : list) if (n.path("amount").decimalValue().intValue() == 400) written = n;
        assertThat(written).isNotNull();
        assertThat(written.path("reference").asString()).isEqualTo(od(today, 3));
        assertThat(written.path("writtenRef").asString()).isEqualTo("142");

        // An older client still sends the number someone typed: ignored, Munim numbers it.
        Customer c = newCustomer(firmA, "Old client");
        Map<String, Object> old = due(c.getId(), null, null, 900);
        old.remove("writtenRef");
        old.put("reference", "999");
        save(firmA, List.of(old));
        assertThat(jdbc.queryForMap("SELECT reference, written_ref FROM customer_opening_dues WHERE customer_id = ?", c.getId()))
                .containsEntry("reference", od(today, 5)).containsEntry("written_ref", null);
        // A written number with no letter or digit in it is none.
        save(firmA, List.of(due(c.getId(), " - ", null, 901)));
        assertThat(jdbc.queryForObject("SELECT written_ref FROM customer_opening_dues WHERE id = ?", String.class,
                lastDueId(c.getId()))).isNull();
    }

    @Test
    void aBillMadeInBetween_neitherTakesNorSkipsANumber() throws Exception {
        long product = product(firmA, "Ghee", 500, 100, null);
        save(firmA, List.of(due(customerA.getId(), null, null, 100), due(customerA.getId(), null, null, 200)));
        JsonNode bill1 = dueBill(firmA, customerA.getId(), product, 1);
        save(firmA, List.of(due(customerA.getId(), null, null, 300)));
        JsonNode bill2 = dueBill(firmA, customerA.getId(), product, 1);

        assertThat(numbers(firmA)).containsExactly(od(today, 1), od(today, 2), od(today, 3));
        assertThat(List.of(bill1.path("billNumber").asString(), bill2.path("billNumber").asString()))
                .containsExactly(today.format(DMY) + "-0001", today.format(DMY) + "-0002");
        assertThat(jdbc.queryForObject("SELECT last_value FROM bill_sequences WHERE shop_id = ?", Integer.class, firmA.getId()))
                .isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT last_value FROM opening_due_sequences WHERE shop_id = ?", Integer.class,
                firmA.getId())).isEqualTo(3);
    }

    @Test
    void savesAtTheSameTime_getDifferentNumbers_inTurn() throws Exception {
        // Through the API: two imports at once, five rounds, different amounts so none is a repeat.
        Customer other = newCustomer(firmA, "Second customer");
        ExecutorService pool = Executors.newFixedThreadPool(6);
        try {
            List<String> given = new ArrayList<>();
            for (int round = 0; round < 5; round++) {
                CountDownLatch go = new CountDownLatch(1);
                List<Future<JsonNode>> saves = new ArrayList<>();
                for (Customer c : List.of(customerA, other)) {
                    int base = 1000 * (round + 1) + (c == other ? 500 : 0);
                    saves.add(pool.submit(() -> {
                        go.await();
                        return save(firmA, IntStream.range(0, 4).mapToObj(i -> due(c.getId(), null, null, base + i)).toList());
                    }));
                }
                go.countDown();
                for (Future<JsonNode> f : saves) {
                    List<String> mine = new ArrayList<>();
                    for (JsonNode n : f.get(30, TimeUnit.SECONDS).path("customers").get(0).path("numbers")) mine.add(n.asString());
                    assertThat(mine).hasSize(4);
                    given.addAll(mine);
                }
            }
            assertThat(given).containsExactlyInAnyOrderElementsOf(IntStream.rangeClosed(1, 40).mapToObj(n -> od(today, n)).toList());
            assertThat(numbers(firmA)).containsExactlyInAnyOrderElementsOf(given);

            // The counter itself, with no import lock around it: six at once, each taking 1 to 3
            // numbers at a time in its own transaction.
            TransactionTemplate tx = new TransactionTemplate(transactions);
            LocalDate day = today.minusDays(30);
            CountDownLatch go = new CountDownLatch(1);
            List<Future<List<List<String>>>> takers = new ArrayList<>();
            for (int t = 0; t < 6; t++) {
                takers.add(pool.submit(() -> {
                    go.await();
                    List<List<String>> runs = new ArrayList<>();
                    for (int i = 0; i < 10; i++) {
                        int count = 1 + i % 3;
                        runs.add(tx.execute(s -> generator.generate(firmB.getId(), day, count)));
                    }
                    return runs;
                }));
            }
            go.countDown();
            List<String> all = new ArrayList<>();
            for (Future<List<List<String>>> f : takers) {
                for (List<String> run : f.get(60, TimeUnit.SECONDS)) {
                    // Each call's numbers are one after another.
                    int firstN = Integer.parseInt(run.get(0).substring(run.get(0).lastIndexOf('-') + 1));
                    assertThat(run).containsExactlyElementsOf(IntStream.range(0, run.size()).mapToObj(i -> od(day, firstN + i)).toList());
                    all.addAll(run);
                }
            }
            int total = 6 * (1 + 2 + 3 + 1 + 2 + 3 + 1 + 2 + 3 + 1);
            assertThat(all).containsExactlyInAnyOrderElementsOf(IntStream.rangeClosed(1, total).mapToObj(n -> od(day, n)).toList());
        } finally {
            pool.shutdown();
        }
    }

    @Test
    void anEdit_cantChangeTheNumber_orTheWrittenOne() throws Exception {
        LocalDate d = today.minusDays(20);
        save(firmA, List.of(due(customerA.getId(), "142", d, 600)));
        long id = lastDueId(customerA.getId());

        Map<String, Object> edit = new HashMap<>();
        edit.put("reference", "999");
        edit.put("writtenRef", "555");
        edit.put("billDate", d.plusDays(2).toString());
        edit.put("amount", 650);
        MvcResult r = call(owner, firmA, put("/api/v1/customers/" + customerA.getId() + "/opening-dues/" + id), edit);
        assertStatus(r, 200);
        assertThat(body(r).path("reference").asString()).isEqualTo(od(d, 1));
        assertThat(body(r).path("writtenRef").asString()).isEqualTo("142");
        assertThat(jdbc.queryForMap("SELECT reference, written_ref, bill_date, amount FROM customer_opening_dues WHERE id = ?", id))
                .containsEntry("reference", od(d, 1)).containsEntry("written_ref", "142")
                .containsEntry("bill_date", java.sql.Date.valueOf(d.plusDays(2)));
        assertThat(customerDue(customerA.getId())).isEqualByComparingTo("650");
        // The log has what changed, and the number isn't among it.
        String changes = jdbc.queryForObject("SELECT changes FROM audit_log WHERE shop_id = ? AND action = 'OPENING_DUE_EDITED'",
                String.class, firmA.getId());
        assertThat(changes).contains("\"Amount\"").doesNotContain("Bill no.").doesNotContain("Written as");
    }

    @Test
    void openingDuesSavedBefore_keepThePapersNumberAsANote_getMunimsNumber_andStillCountAsAlreadyThere() throws Exception {
        LocalDate d = today.minusDays(40);
        // One saved before 28 Oct 2026: the number written on the paper was its reference.
        long before = jdbc.queryForObject("""
                INSERT INTO customer_opening_dues (shop_id, customer_id, reference, bill_date, amount, due_amount, source, created_at)
                VALUES (?, ?, '142', ?, 500, 500, 'PHOTO', now()) RETURNING id""", Long.class,
                firmA.getId(), customerA.getId(), java.sql.Date.valueOf(d));
        jdbc.update("UPDATE customers SET total_due = total_due + 500 WHERE id = ?", customerA.getId());
        save(firmA, List.of(due(customerA.getId(), null, null, 700)));
        long numbered = lastDueId(customerA.getId());

        // The one-time copy in data.sql, as on the first start after the change.
        jdbc.update("DELETE FROM app_migrations WHERE name = 'opening_dues_written_ref'");
        try (Connection c = dataSource.getConnection()) {
            ScriptUtils.executeSqlScript(c, new ClassPathResource("data.sql"));
        }
        assertThat(jdbc.queryForMap("SELECT reference, written_ref FROM customer_opening_dues WHERE id = ?", before))
                .containsEntry("reference", "142").containsEntry("written_ref", "142");
        assertThat(jdbc.queryForMap("SELECT reference, written_ref FROM customer_opening_dues WHERE id = ?", numbered))
                .as("Munim's own number is never copied").containsEntry("reference", od(today, 1)).containsEntry("written_ref", null);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM app_migrations WHERE name = 'opening_dues_written_ref'", Integer.class))
                .isEqualTo(1);

        // Then, on the same start, it gets Munim's number of its date (OpeningDueRenumbering).
        jdbc.update("DELETE FROM app_migrations WHERE name = 'opening_dues_renumbered'");
        renumbering.renumber();
        assertThat(jdbc.queryForMap("SELECT reference, written_ref FROM customer_opening_dues WHERE id = ?", before))
                .containsEntry("reference", od(d, 1)).containsEntry("written_ref", "142");

        // Importing that bill again ("Bill 142") adds nothing and names Munim's number; the list shows it too.
        JsonNode again = save(firmA, List.of(due(customerA.getId(), "Bill 142", d, 500)));
        assertThat(again.path("added").asInt()).isZero();
        assertThat(again.path("alreadyThere").get(0).path("reference").asString()).isEqualTo(od(d, 1));
        JsonNode list = body(call(owner, firmA, GET("/api/v1/customers/" + customerA.getId() + "/opening-dues")));
        assertThat(list).extracting(n -> n.path("reference").asString()).containsExactly(od(today, 1), od(d, 1));
        assertThat(customerDue(customerA.getId())).isEqualByComparingTo("1200");
    }
}
