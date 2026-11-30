package com.server.astra;

import com.server.model.Customer;
import com.server.service.SupabaseStorageService;
import jakarta.persistence.EntityManagerFactory;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.math.BigDecimal;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.CRC32;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.SoftAssertions.assertSoftly;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doNothing;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

/**
 * Codex review of main (4 Nov), part 2 (billing, stock, ledger), agent A2a's four findings.
 */
class CodexReviewA2aTest extends AstraTestBase {

    // ------------------------------------------------------------------ 1. logo pixel size

    /** One PNG chunk: length, type, data, CRC. */
    private static void chunk(ByteArrayOutputStream out, String type, byte[] data) {
        byte[] t = type.getBytes(StandardCharsets.US_ASCII);
        out.writeBytes(ByteBuffer.allocate(4).putInt(data.length).array());
        out.writeBytes(t);
        out.writeBytes(data);
        CRC32 crc = new CRC32();
        crc.update(t);
        crc.update(data);
        out.writeBytes(ByteBuffer.allocate(4).putInt((int) crc.getValue()).array());
    }

    /** A PNG whose header says {@code w} x {@code h} RGBA (its pixels left out: only the header matters). */
    private static byte[] pngHeader(int w, int h) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.writeBytes(new byte[] {(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A});
        chunk(out, "IHDR", ByteBuffer.allocate(13).putInt(w).putInt(h).put((byte) 8).put((byte) 6)
                .put((byte) 0).put((byte) 0).put((byte) 0).array());
        chunk(out, "IDAT", new byte[] {0x78, (byte) 0x9C, 0x03, 0x00, 0x00, 0x00, 0x00, 0x01});
        chunk(out, "IEND", new byte[0]);
        return out.toByteArray();
    }

    private static byte[] smallPng() throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(40, 20, BufferedImage.TYPE_INT_ARGB), "png", out);
        return out.toByteArray();
    }

    @Test
    void logoWithHugePixelSizeIsRefused() throws Exception {
        SupabaseStorageService s = spyOf(storage);
        doAnswer(inv -> "https://fake.storage.test/" + inv.getArgument(0))
                .when(s).upload(anyString(), any(byte[].class), anyString());
        doNothing().when(s).deleteByUrl(any());

        byte[] huge = pngHeader(20_000, 20_000);
        MvcResult big = upload(owner, firmA, "/api/v1/media/shop-logo", "logo.png", "image/png", huge);
        String afterBig = jdbc.queryForObject("SELECT logo_url FROM shops WHERE id = ?", String.class, firmA.getId());
        MvcResult small = upload(owner, firmA, "/api/v1/media/shop-logo", "logo.png", "image/png", smallPng());
        String afterSmall = jdbc.queryForObject("SELECT logo_url FROM shops WHERE id = ?", String.class, firmA.getId());
        log("A2a-1", "20000x20000 PNG (" + huge.length + " bytes): HTTP " + status(big) + " logo=" + afterBig
                + "; 40x20 PNG: HTTP " + status(small) + " logo=" + afterSmall);

        assertSoftly(a -> {
            a.assertThat(status(big)).as("20,000 x 20,000 logo").isEqualTo(400);
            a.assertThat(afterBig).as("logo kept for the huge image").isNull();
            a.assertThat(status(small)).as("a normal logo").isEqualTo(200);
            a.assertThat(afterSmall).as("a normal logo is kept").isNotNull();
        });
    }

    // ------------------------------------------------------------------ 2. repeated numbered opening dues

    private Map<String, Object> dueLine(long customerId, String ref, int amount) {
        Map<String, Object> m = new HashMap<>();
        m.put("customerId", customerId);
        m.put("writtenRef", ref);
        m.put("billDate", LocalDate.now().minusDays(10).toString());
        m.put("amount", amount);
        m.put("source", "PHOTO");
        return m;
    }

    @Test
    void repeatedNumberedOpeningDueIsAddedOnce() throws Exception {
        Customer retried = newCustomer(firmA, "Retried");
        Customer three = newCustomer(firmA, "Three");
        Map<String, Object> twice = Map.of("lines", List.of(dueLine(retried.getId(), "B-17", 500), dueLine(retried.getId(), "B-17", 500)));

        MvcResult first = call(owner, firmA, post("/api/v1/customers/opening-dues"), twice);
        MvcResult retry = call(owner, firmA, post("/api/v1/customers/opening-dues"), twice);   // the reply was lost
        MvcResult thrice = call(owner, firmA, post("/api/v1/customers/opening-dues"), Map.of("lines",
                List.of(dueLine(three.getId(), "B-9", 700), dueLine(three.getId(), "B-9", 700), dueLine(three.getId(), "B-9", 700))));

        int retriedRows = jdbc.queryForObject("SELECT count(*) FROM customer_opening_dues WHERE customer_id = ?", Integer.class, retried.getId());
        BigDecimal retriedDue = jdbc.queryForObject("SELECT total_due FROM customers WHERE id = ?", BigDecimal.class, retried.getId());
        int threeRows = jdbc.queryForObject("SELECT count(*) FROM customer_opening_dues WHERE customer_id = ?", Integer.class, three.getId());
        BigDecimal threeDue = jdbc.queryForObject("SELECT total_due FROM customers WHERE id = ?", BigDecimal.class, three.getId());
        log("A2a-2", "HTTP " + status(first) + "/" + status(retry) + "/" + status(thrice) + "; retried: dues=" + retriedRows
                + " totalDue=" + retriedDue + "; three lines: dues=" + threeRows + " totalDue=" + threeDue
                + " | expected 1 due each (500, 700)");
        String firstBody = first.getResponse().getContentAsString();

        assertSoftly(a -> {
            a.assertThat(status(first)).as(firstBody).isIn(200, 201);
            a.assertThat(retriedRows).as("dues after a retried save of two copies of B-17").isEqualTo(1);
            a.assertThat(retriedDue).as("customer due after the retry").isEqualByComparingTo("500");
            a.assertThat(threeRows).as("dues from three copies of B-9 in one save").isEqualTo(1);
            a.assertThat(threeDue).as("customer due from three copies").isEqualByComparingTo("700");
        });
    }

    /**
     * G2 (third review, R2): an undated B-17 already saved stands for one dated B-17, not for every one:
     * two B-17s of different dates add the second, and the same save again adds nothing.
     */
    @Test
    void undatedNumberedOpeningDueStandsForOneDatedBillOnly() throws Exception {
        Customer c = newCustomer(firmA, "Undated G2");
        Map<String, Object> undated = dueLine(c.getId(), "B-17", 500);
        undated.remove("billDate");
        Map<String, Object> lastYear = dueLine(c.getId(), "B-17", 500);
        lastYear.put("billDate", LocalDate.now().minusDays(400).toString());
        Map<String, Object> thisYear = dueLine(c.getId(), "B-17", 500);
        thisYear.put("billDate", LocalDate.now().minusDays(30).toString());

        MvcResult first = call(owner, firmA, post("/api/v1/customers/opening-dues"), Map.of("lines", List.of(undated)));
        MvcResult two = call(owner, firmA, post("/api/v1/customers/opening-dues"), Map.of("lines", List.of(lastYear, thisYear)));
        int afterTwo = jdbc.queryForObject("SELECT count(*) FROM customer_opening_dues WHERE customer_id = ?", Integer.class, c.getId());
        BigDecimal dueAfterTwo = jdbc.queryForObject("SELECT total_due FROM customers WHERE id = ?", BigDecimal.class, c.getId());
        MvcResult retry = call(owner, firmA, post("/api/v1/customers/opening-dues"), Map.of("lines", List.of(lastYear, thisYear)));
        int afterRetry = jdbc.queryForObject("SELECT count(*) FROM customer_opening_dues WHERE customer_id = ?", Integer.class, c.getId());
        BigDecimal dueAfterRetry = jdbc.queryForObject("SELECT total_due FROM customers WHERE id = ?", BigDecimal.class, c.getId());
        log("G2-1", "HTTP " + status(first) + "/" + status(two) + "/" + status(retry) + "; after two dated: dues=" + afterTwo
                + " totalDue=" + dueAfterTwo + "; after the retry: dues=" + afterRetry + " totalDue=" + dueAfterRetry
                + " | expected 2 dues, 1000 both times");
        String twoBody = two.getResponse().getContentAsString();

        assertSoftly(a -> {
            a.assertThat(status(first)).as("undated B-17").isIn(200, 201);
            a.assertThat(status(two)).as(twoBody).isIn(200, 201);
            a.assertThat(afterTwo).as("dues after two B-17s of different dates").isEqualTo(2);
            a.assertThat(dueAfterTwo).as("customer due after them").isEqualByComparingTo("1000");
            a.assertThat(afterRetry).as("dues after the same save again").isEqualTo(2);
            a.assertThat(dueAfterRetry).as("customer due after the retry").isEqualByComparingTo("1000");
        });
    }

    // ------------------------------------------------------------------ 3. retry after the bill moved

    @Test
    void retriedBillPaymentAfterTheBillMovedIsNotTakenAgain() throws Exception {
        long rice = product(firmA, "Rice", 1000, 10);
        Customer sharma = newCustomer(firmA, "Sharma");
        Customer verma = newCustomer(firmA, "Verma");
        long billId = dueBill(firmA, sharma.getId(), rice, 1).path("id").asLong();    // Rs 1,000 due
        Map<String, Object> pay = Map.of("amount", 100, "paymentMode", "CASH", "clientRequestId", "a2a-pay-" + run);

        MvcResult first = call(owner, firmA, post("/api/v1/bills/" + billId + "/payments"), pay);    // reply lost
        MvcResult moved = call(owner, firmA, put("/api/v1/bills/" + billId), Map.of("customerId", verma.getId(),
                "items", List.of(Map.of("productId", rice, "quantity", 1))));                     // someone else moves it
        MvcResult retry = call(owner, firmA, post("/api/v1/bills/" + billId + "/payments"), pay);    // the form sent again

        int onBill = jdbc.queryForObject("SELECT count(*) FROM payments WHERE bill_id = ?", Integer.class, billId);
        BigDecimal billDue = jdbc.queryForObject("SELECT due_amount FROM bills WHERE id = ?", BigDecimal.class, billId);
        BigDecimal sharmaDue = jdbc.queryForObject("SELECT total_due FROM customers WHERE id = ?", BigDecimal.class, sharma.getId());
        BigDecimal vermaDue = jdbc.queryForObject("SELECT total_due FROM customers WHERE id = ?", BigDecimal.class, verma.getId());
        log("A2a-3", "pay HTTP " + status(first) + ", move HTTP " + status(moved) + ", retry HTTP " + status(retry)
                + "; payments on bill=" + onBill + " billDue=" + billDue + " sharma=" + sharmaDue + " verma=" + vermaDue
                + " | expected 0 on bill, bill 1000, sharma -100 (advance), verma 1000");
        String movedBody = moved.getResponse().getContentAsString();

        assertSoftly(a -> {
            a.assertThat(status(first)).as("first payment").isIn(200, 201);
            a.assertThat(status(moved)).as(movedBody).isEqualTo(200);
            a.assertThat(onBill).as("payments on the moved bill after the retry").isZero();
            a.assertThat(billDue).as("moved bill's due").isEqualByComparingTo("1000");
            a.assertThat(sharmaDue).as("Sharma keeps the Rs 100 once").isEqualByComparingTo("-100");
            a.assertThat(vermaDue).as("Verma owes the whole bill").isEqualByComparingTo("1000");
        });
    }

    // ------------------------------------------------------------------ 4. edit after a zero-value return

    @Test
    void billWithAZeroValueReturnCantBeEdited() throws Exception {
        long rice = product(firmA, "Rice", 100, 50);
        Map<String, Object> req = new HashMap<>();
        req.put("items", List.of(Map.of("productId", rice, "quantity", 10)));
        req.put("discountType", "PERCENT");
        req.put("discountAmount", 100);
        req.put("paidAmount", 0);
        MvcResult made = call(owner, firmA, post("/api/v1/bills"), req);              // walk-in, 100% off
        assertStatus(made, 201);
        JsonNode bill = body(made);
        long billId = bill.path("id").asLong();
        long itemId = bill.path("items").get(0).path("id").asLong();

        MvcResult returned = call(owner, firmA, post("/api/v1/bills/" + billId + "/returns"),
                Map.of("items", List.of(Map.of("billItemId", itemId, "quantity", 5)), "restock", true));
        BigDecimal returnedAmount = jdbc.queryForObject("SELECT returned_amount FROM bills WHERE id = ?", BigDecimal.class, billId);
        MvcResult edit = call(owner, firmA, put("/api/v1/bills/" + billId),
                Map.of("items", List.of(Map.of("productId", rice, "quantity", 2))));
        Map<String, Object> row = jdbc.queryForMap("SELECT quantity, returned_quantity FROM bill_items WHERE bill_id = ? ORDER BY id LIMIT 1", billId);
        log("A2a-4", "return HTTP " + status(returned) + " returnedAmount=" + returnedAmount + "; edit HTTP " + status(edit)
                + " row=" + row + " | expected the edit refused (400), the row still 10 with 5 returned");
        String returnedBody = returned.getResponse().getContentAsString();

        assertSoftly(a -> {
            a.assertThat(status(returned)).as(returnedBody).isIn(200, 201);
            a.assertThat(status(edit)).as("edit of a bill with returns").isEqualTo(400);
            a.assertThat(new BigDecimal(row.get("quantity").toString())).as("quantity").isEqualByComparingTo("10");
        });
    }

    // ------------------------------------------------------------------ F2. moved receipts (second review, R2)

    /** A paid edit whose reply was lost, the bill moved, the edit retried: not taken again, and the bill moves on. */
    @Test
    void retriedPaidEditAfterTheBillMovedIsNotTakenAgainAndTheBillMovesOn() throws Exception {
        long rice = product(firmA, "Rice", 1000, 10);
        Customer sharma = newCustomer(firmA, "Sharma F2");
        Customer verma = newCustomer(firmA, "Verma F2");
        long billId = dueBill(firmA, sharma.getId(), rice, 1).path("id").asLong();    // Rs 1,000 due
        Map<String, Object> edit = new HashMap<>();
        edit.put("customerId", sharma.getId());
        edit.put("items", List.of(Map.of("productId", rice, "quantity", 1)));
        edit.put("paidAmount", 100);
        edit.put("paymentMode", "CASH");
        edit.put("clientRequestId", "f2-edit-" + run);
        Map<String, Object> toVerma = Map.of("customerId", verma.getId(), "items", List.of(Map.of("productId", rice, "quantity", 1)));

        MvcResult first = call(owner, firmA, put("/api/v1/bills/" + billId), edit);     // reply lost
        MvcResult moved = call(owner, firmA, put("/api/v1/bills/" + billId), toVerma);  // someone else moves it
        MvcResult retry = call(owner, firmA, put("/api/v1/bills/" + billId), edit);     // the edit sent again
        MvcResult again = call(owner, firmA, put("/api/v1/bills/" + billId), toVerma);  // moved (again)

        BigDecimal taken = jdbc.queryForObject("SELECT coalesce(sum(amount), 0) FROM payments WHERE client_request_id = ?",
                BigDecimal.class, "f2-edit-" + run);
        BigDecimal sharmaDue = jdbc.queryForObject("SELECT total_due FROM customers WHERE id = ?", BigDecimal.class, sharma.getId());
        BigDecimal vermaDue = jdbc.queryForObject("SELECT total_due FROM customers WHERE id = ?", BigDecimal.class, verma.getId());
        log("F2-3", "edit HTTP " + status(first) + ", move HTTP " + status(moved) + ", retry HTTP " + status(retry)
                + ", move again HTTP " + status(again) + "; payments with the id on bills=" + taken + " sharma=" + sharmaDue
                + " verma=" + vermaDue + " | expected 0 on bills, sharma -100, verma 1000, every call 200");
        String againBody = again.getResponse().getContentAsString();

        assertSoftly(a -> {
            a.assertThat(status(first)).as("paid edit").isEqualTo(200);
            a.assertThat(status(moved)).as("move").isEqualTo(200);
            a.assertThat(status(retry)).as("retried edit").isEqualTo(200);
            a.assertThat(status(again)).as(againBody).isEqualTo(200);
            a.assertThat(taken).as("bill payments with the edit's id after the retry").isEqualByComparingTo("0");
            a.assertThat(sharmaDue).as("Sharma keeps the Rs 100 once").isEqualByComparingTo("-100");
            a.assertThat(vermaDue).as("Verma owes the whole bill").isEqualByComparingTo("1000");
        });
    }

    @Autowired EntityManagerFactory emf;

    /** Pays {@code count} payments of Rs 10 on a new Rs 1,000 bill of {@code from}, moves it to {@code to}: the queries it took. */
    private long queriesToMove(long rice, Customer from, Customer to, int count, String tag) throws Exception {
        long billId = dueBill(firmA, from.getId(), rice, 1).path("id").asLong();
        for (int i = 0; i < count; i++) {
            assertThat(status(call(owner, firmA, post("/api/v1/bills/" + billId + "/payments"),
                    Map.of("amount", 10, "paymentMode", "CASH", "clientRequestId", "g2-" + tag + i + "-" + run)))).isIn(200, 201);
        }
        Statistics stats = emf.unwrap(SessionFactory.class).getStatistics();
        stats.setStatisticsEnabled(true);
        stats.clear();
        MvcResult moved = call(owner, firmA, put("/api/v1/bills/" + billId), Map.of("customerId", to.getId(),
                "items", List.of(Map.of("productId", rice, "quantity", 1))));
        long queries = stats.getQueryExecutionCount();
        stats.setStatisticsEnabled(false);
        assertThat(status(moved)).as(moved.getResponse().getContentAsString()).isEqualTo(200);
        return queries;
    }

    /** G2 (third review, R2): moving a bill off its customer looks up its payments' moved ids once, not once each. */
    @Test
    void movingABillLooksUpMovedIdsOnceForAllItsPayments() throws Exception {
        long rice = product(firmA, "Rice G2", 1000, 10);
        Customer sharma = newCustomer(firmA, "Sharma G2");
        Customer verma = newCustomer(firmA, "Verma G2");

        long one = queriesToMove(rice, sharma, verma, 1, "one");
        long eight = queriesToMove(rice, sharma, verma, 8, "eight");

        int kept = jdbc.queryForObject("SELECT count(*) FROM customer_payments WHERE customer_id = ? AND client_request_id LIKE 'moved:%'",
                Integer.class, sharma.getId());
        BigDecimal sharmaDue = jdbc.queryForObject("SELECT total_due FROM customers WHERE id = ?", BigDecimal.class, sharma.getId());
        log("G2-3", "queries to move a bill with 1 payment=" + one + ", with 8=" + eight + "; moved ids kept=" + kept
                + " sharma=" + sharmaDue + " | expected the same number of queries, 9 ids kept, sharma -90");

        assertSoftly(a -> {
            a.assertThat(eight - one).as("extra queries for 7 more payments").isLessThan(7);
            a.assertThat(kept).as("each payment kept under its moved id").isEqualTo(9);
            a.assertThat(sharmaDue).as("Sharma keeps the Rs 90").isEqualByComparingTo("-90");
        });
    }

    /** A Customers-page payment's id never stands for a bill payment with the same id (ids are per bill there). */
    @Test
    void billPaymentWithAnIdACustomerPaymentUsedIsStillRecorded() throws Exception {
        long rice = product(firmA, "Rice", 1000, 10);
        Customer gupta = newCustomer(firmA, "Gupta F2");
        Customer jain = newCustomer(firmA, "Jain F2");
        dueBill(firmA, gupta.getId(), rice, 1);
        long billId = dueBill(firmA, jain.getId(), rice, 1).path("id").asLong();
        String id = "f2-same-" + run;

        MvcResult onAccount = call(owner, firmA, post("/api/v1/customers/" + gupta.getId() + "/payments"),
                Map.of("amount", 100, "paymentMode", "CASH", "clientRequestId", id));
        MvcResult onBill = call(owner, firmA, post("/api/v1/bills/" + billId + "/payments"),
                Map.of("amount", 200, "paymentMode", "CASH", "clientRequestId", id));

        int recorded = jdbc.queryForObject("SELECT count(*) FROM payments WHERE bill_id = ?", Integer.class, billId);
        BigDecimal jainDue = jdbc.queryForObject("SELECT total_due FROM customers WHERE id = ?", BigDecimal.class, jain.getId());
        log("F2-4", "account HTTP " + status(onAccount) + ", bill HTTP " + status(onBill) + "; payments on bill=" + recorded
                + " jain=" + jainDue + " | expected 1 on the bill, jain 800");

        assertSoftly(a -> {
            a.assertThat(status(onAccount)).as("customer payment").isIn(200, 201);
            a.assertThat(status(onBill)).as("bill payment").isIn(200, 201);
            a.assertThat(recorded).as("the bill payment is recorded").isEqualTo(1);
            a.assertThat(jainDue).as("Jain's due").isEqualByComparingTo("800");
        });
    }
}
