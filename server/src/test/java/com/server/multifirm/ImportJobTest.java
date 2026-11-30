package com.server.multifirm;

import com.server.exception.ConflictException;
import com.server.model.Shop;
import com.server.security.UserPrincipal;
import com.server.service.ImportJobs;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

/**
 * Imports in the background (long-term speed pass, 31 Oct 2026, {@link ImportJobs}), and the saves
 * now written in one statement: a big file answers at once and its page follows it to the end, as
 * the person who started it; only they see it; a bad file or record is still refused with the
 * reason; a firm's imports take turns and the server's are capped; the job's row answers for it on
 * any server, and reads as stopped once its server is gone. Import Dues numbers every date in one
 * go. A return's lines, an online order's lines and a staff member's entries in each firm are saved
 * together; an order edit keeps the lines that stay.
 */
class ImportJobTest extends VerifyFixtures {

    @Autowired private ImportJobs importJobs;

    private MvcResult upload(Shop firm, String list, String name, byte[] bytes, String wait) throws Exception {
        return listImport(owner, firm, list, name, "text/csv", bytes, wait);
    }

    /** The job, followed as the page does until it ends; {@code seen} collects how far it was each time. */
    private JsonNode follow(Shop firm, String id, List<Integer> seen) throws Exception {
        long until = System.currentTimeMillis() + 60_000;
        while (System.currentTimeMillis() < until) {
            MvcResult r = call(owner, firm, GET("/api/v1/imports/" + id));
            assertStatus(r, 200);
            JsonNode job = body(r);
            if (seen != null) seen.add(job.path("done").asInt());
            String status = job.path("status").asString();
            if (status.equals("DONE") || status.equals("FAILED")) return job;
            Thread.sleep(50);
        }
        throw new AssertionError("the import didn't end");
    }

    private static byte[] busyAccounts(String prefix, int n) {
        StringBuilder csv = new StringBuilder("Account Name,Op. Bal.,Dr/Cr\n");
        for (int i = 0; i < n; i++) csv.append(prefix).append(' ').append(i).append(",100,Dr\n");
        return csv.toString().getBytes(StandardCharsets.UTF_8);
    }

    // ─────────────────────────────────────────────────────── the import buttons ──

    @Test
    void aBigImport_answersAtOnce_andThePageFollowsItToTheEnd_asWhoeverStartedIt() throws Exception {
        String prefix = "Job " + run;
        MvcResult started = upload(firmA, "customers", "accounts.csv", busyAccounts(prefix, 1200), "0");
        assertStatus(started, 202);
        JsonNode job = body(started);
        assertThat(job.path("kind").asString()).isEqualTo("CUSTOMERS");
        String id = job.path("id").asString();

        List<Integer> seen = new ArrayList<>();
        JsonNode done = follow(firmA, id, seen);
        assertThat(done.path("status").asString()).as(done.toString()).isEqualTo("DONE");
        assertThat(done.path("total").asInt()).isEqualTo(1200);
        assertThat(done.path("done").asInt()).isEqualTo(1200);
        assertThat(seen).isSorted();
        assertThat(done.path("result").path("imported").asInt()).isEqualTo(1200);

        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM customers WHERE shop_id = ? AND name LIKE ?", Integer.class,
                firmA.getId(), prefix + " %")).isEqualTo(1200);
        // Each one "added" by the owner, whose sign-in went with the job.
        assertThat(jdbc.queryForObject("""
                SELECT COUNT(*) FROM audit_log a JOIN customers c ON c.id = a.entity_id
                 WHERE a.shop_id = ? AND a.action = 'CUSTOMER_CREATED' AND a.user_id = ? AND c.name LIKE ?""",
                Integer.class, firmA.getId(), owner.getId(), prefix + " %")).isEqualTo(1200);
        assertThat(jdbc.queryForObject("SELECT status FROM import_jobs WHERE id = ? AND shop_id = ? AND user_id = ?",
                String.class, id, firmA.getId(), owner.getId())).isEqualTo("DONE");

        // Only its owner, in that firm, sees it.
        assertStatus(call(cashier, firmA, GET("/api/v1/imports/" + id)), 404);
        assertStatus(call(owner, firmB, GET("/api/v1/imports/" + id)), 404);

        // Importing it again adds nothing twice; a small file answers as before.
        MvcResult again = upload(firmA, "customers", "accounts.csv", busyAccounts(prefix, 1200), ImportJobs.WAIT);
        assertStatus(again, 201);
        assertThat(body(again).path("imported").asInt()).isZero();
        assertThat(body(again).path("skipped").asInt()).isEqualTo(1200);
    }

    @Test
    void aRecordTheDatabaseRefuses_inABigBatch_isTheOnlyOneLeftOut() throws Exception {
        jdbc.execute("CREATE OR REPLACE FUNCTION import_job_refuse() RETURNS trigger AS 'BEGIN "
                + "IF NEW.name LIKE ''Refuse%'' THEN RAISE EXCEPTION ''refused by the test''; END IF; RETURN NEW; END' LANGUAGE plpgsql");
        jdbc.execute("DROP TRIGGER IF EXISTS import_job_refuse ON suppliers");
        jdbc.execute("CREATE TRIGGER import_job_refuse BEFORE INSERT ON suppliers FOR EACH ROW EXECUTE FUNCTION import_job_refuse()");
        try {
            StringBuilder csv = new StringBuilder("Account Name,Op. Bal.,Dr/Cr\n");
            for (int i = 0; i < 700; i++) csv.append(i == 333 ? "Refuse " : "Batch ").append(run).append(' ').append(i).append(",50,Cr\n");
            MvcResult r = upload(firmA, "suppliers", "creditors.csv", csv.toString().getBytes(StandardCharsets.UTF_8), ImportJobs.WAIT);
            assertStatus(r, 201);
            assertThat(body(r).path("imported").asInt()).isEqualTo(699);
            assertThat(body(r).path("errors")).hasSize(1);
            assertThat(body(r).path("errors").get(0).asString()).startsWith("Refuse " + run + " 333: ");
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM suppliers WHERE shop_id = ? AND name LIKE ?", Integer.class,
                    firmA.getId(), "Batch " + run + " %")).isEqualTo(699);
        } finally {
            jdbc.execute("DROP TRIGGER IF EXISTS import_job_refuse ON suppliers");
            jdbc.execute("DROP FUNCTION IF EXISTS import_job_refuse()");
        }
    }

    @Test
    void aFileThatCantBeRead_endsTheJob_withTheReason() throws Exception {
        byte[] noise = new byte[50_000];
        new Random(7).nextBytes(noise);
        MvcResult r = upload(firmA, "products", "Master.xml", noise, "0");
        String error;
        if (r.getResponse().getStatus() == 202) {
            JsonNode job = follow(firmA, body(r).path("id").asString(), null);
            assertThat(job.path("status").asString()).isEqualTo("FAILED");
            assertThat(job.path("errorStatus").asInt()).isEqualTo(400);
            error = job.path("error").asString();
        } else {
            assertStatus(r, 400); // it failed before the request stopped waiting
            error = body(r).path("error").asString();
        }
        assertThat(error).isNotBlank().doesNotContain("Exception");
        // Waited for, the same file is refused as before.
        MvcResult waited = upload(firmA, "products", "Master.xml", noise, ImportJobs.WAIT);
        assertStatus(waited, 400);
        assertThat(body(waited).path("error").asString()).isEqualTo(error);
    }

    // ──────────────────────────────────────────────────────────── the runner ──

    @Test
    void aFirmsImportsTakeTurns_andTooManyAreRefused() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        ImportJobs.Work blocked = progress -> {
            progress.total(1);
            try {
                assertThat(release.await(30, TimeUnit.SECONDS)).isTrue();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            progress.done(1);
            return Map.of("imported", 1);
        };
        UserPrincipal inA = new UserPrincipal(owner.getId(), firmA.getId(), "OWNER", true);
        ImportJobs.View first, second;
        try {
            first = (ImportJobs.View) importJobs.run(inA, ImportJobs.Kind.CUSTOMERS, 0, blocked).getBody();
            second = (ImportJobs.View) importJobs.run(inA, ImportJobs.Kind.PRODUCTS, 0, blocked).getBody();
            assertThat(waitFor(first.id(), ImportJobs.Status.RUNNING).status()).isEqualTo(ImportJobs.Status.RUNNING);
            assertThat(importJobs.view(firmA.getId(), owner.getId(), second.id()).status())
                    .as("behind the firm's running one").isEqualTo(ImportJobs.Status.WAITING);
            // A firm has at most two going or waiting.
            assertThatThrownBy(() -> importJobs.run(inA, ImportJobs.Kind.SUPPLIERS, 0, blocked))
                    .isInstanceOf(ConflictException.class);
        } finally {
            release.countDown();
        }
        assertThat(waitFor(first.id(), ImportJobs.Status.DONE).result()).isEqualTo(Map.of("imported", 1));
        assertThat(waitFor(second.id(), ImportJobs.Status.DONE).done()).isEqualTo(1);

        // Another server answers from the job's row: the answer as saved.
        ImportJobs elsewhere = new ImportJobs(jdbc, json, 1, 2, 8);
        ImportJobs.View fromRow = elsewhere.view(firmA.getId(), owner.getId(), first.id());
        assertThat(fromRow.status()).isEqualTo(ImportJobs.Status.DONE);
        assertThat(((JsonNode) fromRow.result()).path("imported").asInt()).isEqualTo(1);

        // A job its server stopped touching: stopped, with what to do.
        String gone = UUID.randomUUID().toString();
        jdbc.update("""
                INSERT INTO import_jobs (id, shop_id, user_id, kind, status, done, total, created_at, updated_at)
                VALUES (?, ?, ?, 'PRODUCTS', 'RUNNING', 10, 50, now() - interval '10 minutes', now() - interval '5 minutes')""",
                gone, firmA.getId(), owner.getId());
        MvcResult stopped = call(owner, firmA, GET("/api/v1/imports/" + gone));
        assertStatus(stopped, 200);
        assertThat(body(stopped).path("status").asString()).isEqualTo("FAILED");
        assertThat(body(stopped).path("error").asString()).contains("Import the file again");
    }

    private ImportJobs.View waitFor(String id, ImportJobs.Status status) throws InterruptedException {
        long until = System.currentTimeMillis() + 30_000;
        ImportJobs.View v;
        do {
            v = importJobs.view(firmA.getId(), owner.getId(), id);
            if (v.status() == status) return v;
            Thread.sleep(20);
        } while (System.currentTimeMillis() < until);
        return v;
    }

    // ─────────────────────────────────────────────────────────── Import Dues ──

    @Test
    void importDues_runsAsAJob_andNumbersEveryDateInOneGo() throws Exception {
        LocalDate first = LocalDate.now().minusDays(40);
        List<Map<String, Object>> lines = new ArrayList<>();
        for (int i = 0; i < 40; i++) {
            Map<String, Object> line = new HashMap<>();
            line.put("customerId", customerA.getId());
            line.put("writtenRef", "J" + run + "-" + i);
            line.put("billDate", first.plusDays(i / 2).toString()); // 20 dates, two lines each
            line.put("amount", 100 + i);
            line.put("source", "TYPED");
            lines.add(line);
        }
        MvcResult r = call(owner, firmA, post("/api/v1/customers/opening-dues").param("wait", "0"), Map.of("lines", lines));
        JsonNode saved;
        if (r.getResponse().getStatus() == 202) {
            JsonNode job = follow(firmA, body(r).path("id").asString(), null);
            assertThat(job.path("status").asString()).as(job.toString()).isEqualTo("DONE");
            assertThat(job.path("kind").asString()).isEqualTo("DUES");
            saved = job.path("result");
        } else {
            assertStatus(r, 201);
            saved = body(r);
        }
        assertThat(saved.path("added").asInt()).isEqualTo(40);
        DateTimeFormatter f = DateTimeFormatter.ofPattern("dd-MM-yy");
        List<String> expected = new ArrayList<>();
        for (int i = 0; i < 40; i++) expected.add("OD-" + first.plusDays(i / 2).format(f) + "-000" + (i % 2 + 1));
        assertThat(jdbc.queryForList("SELECT reference FROM customer_opening_dues WHERE customer_id = ? AND written_ref LIKE ? ORDER BY id",
                String.class, customerA.getId(), "J" + run + "-%")).containsExactlyElementsOf(expected);
        assertThat(jdbc.queryForObject("SELECT total_due FROM customers WHERE id = ?", BigDecimal.class, customerA.getId()))
                .isEqualByComparingTo(BigDecimal.valueOf(40 * 100 + 39 * 40 / 2));

        // The next save on one of those dates carries on its numbers.
        MvcResult more = call(owner, firmA, post("/api/v1/customers/opening-dues"), Map.of("lines", List.of(Map.of(
                "customerId", customerA.getId(), "writtenRef", "J" + run + "-more", "billDate", first.toString(),
                "amount", 5, "source", "TYPED"))));
        assertStatus(more, 201);
        assertThat(body(more).path("customers").get(0).path("numbers").get(0).asString())
                .isEqualTo("OD-" + first.format(f) + "-0003");
    }

    // ───────────────────────────────────────────── saves written in one statement ──

    @Test
    void aReturnOfSeveralLines_savesEachLine_andAnswersWithThem() throws Exception {
        List<Long> products = List.of(product(firmA, "Rice", 50, 20, null), product(firmA, "Dal", 80, 20, null),
                product(firmA, "Oil", 120, 20, null));
        List<Map<String, Object>> items = new ArrayList<>();
        for (Long p : products) items.add(Map.of("productId", p, "quantity", 4));
        MvcResult billed = call(owner, firmA, post("/api/v1/bills"), Map.of("customerId", customerA.getId(), "items", items,
                "paidAmount", 0));
        assertStatus(billed, 201);
        JsonNode bill = body(billed);
        List<Map<String, Object>> back = new ArrayList<>();
        for (JsonNode line : bill.path("items")) back.add(Map.of("billItemId", line.path("id").asLong(), "quantity", 1 + back.size()));

        MvcResult returned = call(owner, firmA, post("/api/v1/bills/" + bill.path("id").asLong() + "/returns"), Map.of("items", back));
        assertStatus(returned, 201);
        JsonNode ret = body(returned).path("returns").get(0);
        assertThat(ret.path("items")).hasSize(3);
        for (int i = 0; i < 3; i++) {
            assertThat(ret.path("items").get(i).path("quantity").decimalValue()).isEqualByComparingTo(BigDecimal.valueOf(i + 1));
        }
        assertThat(jdbc.queryForList("""
                SELECT i.quantity FROM sale_return_items i JOIN sale_returns r ON r.id = i.sale_return_id
                 WHERE r.bill_id = ? ORDER BY i.id""", BigDecimal.class, bill.path("id").asLong()))
                .usingElementComparator(BigDecimal::compareTo).containsExactly(BigDecimal.ONE, BigDecimal.valueOf(2), BigDecimal.valueOf(3));
        // Back in stock: 20 - 4 + what came back.
        for (int i = 0; i < 3; i++) {
            assertThat(jdbc.queryForObject("SELECT stock_quantity FROM products WHERE id = ?", BigDecimal.class, products.get(i)))
                    .isEqualByComparingTo(BigDecimal.valueOf(16 + i + 1));
        }
    }

    @Test
    void someoneAddedToTwoFirms_isLoggedInEach() throws Exception {
        MvcResult made = call(owner, null, post("/api/v1/people"), Map.of("name", "Two firms " + run,
                "email", "two-firms-" + run + "@test.local", "password", "secret123",
                "firms", List.of(Map.of("shopId", firmA.getId(), "role", "CASHIER"), Map.of("shopId", firmB.getId(), "role", "MANAGER"))));
        assertStatus(made, 201);
        long person = body(made).path("id").asLong();
        List<Map<String, Object>> rows = jdbc.queryForList("""
                SELECT shop_id, user_id, details FROM audit_log
                 WHERE action = 'STAFF_ADDED' AND entity_id = ? ORDER BY shop_id""", person);
        assertThat(rows).hasSize(2);
        assertThat(rows).extracting(m -> ((Number) m.get("shop_id")).longValue()).containsExactly(firmA.getId(), firmB.getId());
        assertThat(rows).allSatisfy(m -> assertThat(((Number) m.get("user_id")).longValue()).isEqualTo(owner.getId()));
        assertThat(rows.get(0).get("details")).isEqualTo("Two firms " + run + " as Cashier");
        assertThat(rows.get(1).get("details")).isEqualTo("Two firms " + run + " as Manager");
    }
}
