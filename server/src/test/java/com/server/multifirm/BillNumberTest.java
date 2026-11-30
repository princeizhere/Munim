package com.server.multifirm;

import tools.jackson.databind.JsonNode;
import com.server.model.Customer;
import com.server.model.Shop;
import com.server.service.BillNumberGenerator;
import com.server.util.BusinessZone;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

/**
 * No bill number is given twice in a firm (30 Oct 2026, the owner: "No bill should have the same
 * number"). Munim's number is DD-MM-YY-NNNN: the day in India, then a counter per firm and day
 * (BillNumberGenerator, bill_sequences), taken with one atomic upsert. Checked here:
 * <ul>
 *   <li>many bills saved at once, in two firms, get different numbers, one after another with no
 *       gaps, each firm counting its own; the counter alone, in parallel transactions, too;</li>
 *   <li>a deleted bill's number is never given again; an edit, a cancel and returns keep the number
 *       (a return is numbered from its bill: -R1, -R2);</li>
 *   <li>the database refuses a repeat within a firm, for bills and for returns, while another
 *       firm may have the same number (each firm counts its own).</li>
 * </ul>
 */
class BillNumberTest extends VerifyFixtures {

    @Autowired private BillNumberGenerator generator;
    @Autowired private PlatformTransactionManager transactions;

    private static final DateTimeFormatter DMY = DateTimeFormatter.ofPattern("dd-MM-yy");

    /** Today's number {@code n}: "30-10-26-0007". */
    private static String today(int n) {
        return LocalDate.now(BusinessZone.ZONE).format(DMY) + "-" + String.format("%04d", n);
    }

    private static List<String> todays(int from, int to) {
        return IntStream.rangeClosed(from, to).mapToObj(BillNumberTest::today).toList();
    }

    private List<String> numbers(Shop firm) {
        return jdbc.queryForList("SELECT bill_number FROM bills WHERE shop_id = ? ORDER BY id", String.class, firm.getId());
    }

    @Test
    void manyBillsSavedAtOnce_getDifferentNumbers_inTurn_eachFirmCountingItsOwn() throws Exception {
        long productA = product(firmA, "Rush", 10, 100_000, null);
        long productB = product(firmB, "Rush", 10, 100_000, null);
        int threads = 12, each = 5;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            CountDownLatch go = new CountDownLatch(1);
            List<Future<List<String>>> saves = new ArrayList<>();
            List<Shop> firmOf = new ArrayList<>();
            for (int t = 0; t < threads; t++) {
                Shop firm = t % 3 == 0 ? firmB : firmA; // 8 threads in A, 4 in B
                long product = firm == firmA ? productA : productB;
                Customer c = newCustomer(firm, "Rush " + t);
                firmOf.add(firm);
                saves.add(pool.submit(() -> {
                    go.await();
                    List<String> mine = new ArrayList<>();
                    for (int i = 0; i < each; i++) mine.add(dueBill(firm, c.getId(), product, 1).path("billNumber").asString());
                    return mine;
                }));
            }
            go.countDown();
            List<String> givenA = new ArrayList<>(), givenB = new ArrayList<>();
            for (int t = 0; t < threads; t++) {
                List<String> mine = saves.get(t).get(120, TimeUnit.SECONDS);
                // One thread's bills come one after another, so their numbers go up.
                assertThat(mine).isSorted();
                (firmOf.get(t) == firmA ? givenA : givenB).addAll(mine);
            }
            // Every number once, none skipped: 0001 to 0040 in A, 0001 to 0020 in B.
            assertThat(givenA).doesNotHaveDuplicates().containsExactlyInAnyOrderElementsOf(todays(1, 8 * each));
            assertThat(givenB).doesNotHaveDuplicates().containsExactlyInAnyOrderElementsOf(todays(1, 4 * each));
            assertThat(numbers(firmA)).containsExactlyInAnyOrderElementsOf(givenA);
            assertThat(numbers(firmB)).containsExactlyInAnyOrderElementsOf(givenB);
            // The numbers follow the order the bills were saved in (a bill's id is taken while it holds the counter).
            assertThat(numbers(firmA)).isSorted();
            assertThat(numbers(firmB)).isSorted();

            // The counter alone, in parallel transactions with nothing else locked: still each once.
            TransactionTemplate tx = new TransactionTemplate(transactions);
            CountDownLatch again = new CountDownLatch(1);
            List<Future<List<String>>> takers = new ArrayList<>();
            for (int t = 0; t < 8; t++) {
                takers.add(pool.submit(() -> {
                    again.await();
                    List<String> mine = new ArrayList<>();
                    for (int i = 0; i < 10; i++) mine.add(tx.execute(s -> generator.generate(firmC.getId())));
                    return mine;
                }));
            }
            again.countDown();
            List<String> taken = new ArrayList<>();
            for (Future<List<String>> f : takers) taken.addAll(f.get(60, TimeUnit.SECONDS));
            assertThat(taken).doesNotHaveDuplicates().containsExactlyInAnyOrderElementsOf(todays(1, 80));
        } finally {
            pool.shutdown();
        }
    }

    @Test
    void aDeletedBillsNumber_isNeverGivenAgain_andAnEditACancelOrAReturnKeepsIt() throws Exception {
        long product = product(firmA, "Atta", 40, 1000, null);
        Customer c = newCustomer(firmA, "Numbers");
        JsonNode one = dueBill(firmA, c.getId(), product, 3);
        JsonNode two = dueBill(firmA, c.getId(), product, 2);
        JsonNode three = dueBill(firmA, c.getId(), product, 1);
        assertThat(List.of(one, two, three)).extracting(b -> b.path("billNumber").asString()).containsExactlyElementsOf(todays(1, 3));

        // The newest one deleted: its number isn't given to the next bill, nor after another delete.
        assertStatus(call(owner, firmA, delete("/api/v1/bills/" + three.path("id").asLong()), Map.of("reason", "Made twice")), 204);
        JsonNode four = dueBill(firmA, c.getId(), product, 1);
        assertThat(four.path("billNumber").asString()).isEqualTo(today(4));
        assertStatus(call(owner, firmA, delete("/api/v1/bills/" + four.path("id").asLong()), Map.of("reason", "Made twice")), 204);
        assertThat(dueBill(firmA, c.getId(), product, 1).path("billNumber").asString()).isEqualTo(today(5));

        // Edited, cancelled: the same number.
        long twoId = two.path("id").asLong();
        assertStatus(call(owner, firmA, put("/api/v1/bills/" + twoId), Map.of("customerId", c.getId(),
                "items", List.of(Map.of("productId", product, "quantity", 4)))), 200);
        assertThat(body(call(owner, firmA, GET("/api/v1/bills/" + twoId))).path("billNumber").asString()).isEqualTo(today(2));
        assertStatus(call(owner, firmA, patch("/api/v1/bills/" + twoId + "/cancel")), 200);
        assertThat(body(call(owner, firmA, GET("/api/v1/bills/" + twoId))).path("billNumber").asString()).isEqualTo(today(2));

        // Two returns on bill 1: numbered from it, one after the other.
        long line = one.path("items").get(0).path("id").asLong();
        for (int i = 0; i < 2; i++) {
            assertStatus(call(owner, firmA, post("/api/v1/bills/" + one.path("id").asLong() + "/returns"),
                    Map.of("items", List.of(Map.of("billItemId", line, "quantity", 1)))), 201);
        }
        assertThat(jdbc.queryForList("SELECT return_number FROM sale_returns WHERE bill_id = ? ORDER BY id", String.class,
                one.path("id").asLong())).containsExactly(today(1) + "-R1", today(1) + "-R2");
        assertThat(body(call(owner, firmA, GET("/api/v1/bills/" + one.path("id").asLong()))).path("billNumber").asString())
                .isEqualTo(today(1));

        // Every number the firm has given, live or deleted, once.
        List<String> given = new ArrayList<>(numbers(firmA));
        given.addAll(jdbc.queryForList("SELECT split_part(details, ' · ', 1) FROM audit_log WHERE shop_id = ? AND action = 'BILL_DELETED'",
                String.class, firmA.getId()));
        assertThat(given).doesNotHaveDuplicates().containsExactlyInAnyOrderElementsOf(todays(1, 5));
    }

    @Test
    void theDatabase_refusesARepeatInAFirm_whileAnotherFirmMayHaveTheSameNumber() throws Exception {
        long productA = product(firmA, "Oil", 120, 100, null);
        long productB = product(firmB, "Oil", 120, 100, null);
        JsonNode a1 = dueBill(firmA, customerA.getId(), productA, 1);
        JsonNode a2 = dueBill(firmA, customerA.getId(), productA, 1);
        JsonNode b1 = dueBill(firmB, customerB.getId(), productB, 1);
        // Each firm counts its own: firm B's first bill of the day is 0001 too.
        assertThat(a1.path("billNumber").asString()).isEqualTo(today(1));
        assertThat(b1.path("billNumber").asString()).isEqualTo(today(1));

        // Within a firm, the database refuses a repeat whatever writes it.
        assertThatThrownBy(() -> jdbc.update("UPDATE bills SET bill_number = ? WHERE id = ?",
                a1.path("billNumber").asString(), a2.path("id").asLong()))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("uk_bills_shop_bill_number");
        assertThat(numbers(firmA)).containsExactly(today(1), today(2));

        // A return's number too.
        assertThat(jdbc.queryForObject("SELECT count(*) FROM pg_indexes WHERE indexname = 'uk_sale_returns_shop_number'",
                Integer.class)).isOne();
        JsonNode a3 = dueBill(firmA, customerA.getId(), productA, 1);
        for (JsonNode b : List.of(a1, a3)) {
            assertStatus(call(owner, firmA, post("/api/v1/bills/" + b.path("id").asLong() + "/returns"),
                    Map.of("items", List.of(Map.of("billItemId", b.path("items").get(0).path("id").asLong(), "quantity", 1)))), 201);
        }
        assertThatThrownBy(() -> jdbc.update("UPDATE sale_returns SET return_number = ? WHERE bill_id = ?",
                today(1) + "-R1", a3.path("id").asLong()))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("uk_sale_returns_shop_number");
    }
}
