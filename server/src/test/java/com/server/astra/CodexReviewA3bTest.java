package com.server.astra;

import com.server.StubWhatsAppGateway;
import com.server.model.Customer;
import com.server.service.WhatsAppSender;
import com.server.service.WhatsAppService;
import com.server.whatsapp.WhatsAppSettings;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

/**
 * Codex review of main (4 Nov), part 3 (WhatsApp), agent A3b. Meta is never called: {@link StubWhatsAppGateway}
 * answers for it. Made-up keys only.
 */
@TestPropertySource(properties = {
        "app.whatsapp.app-id=1234500001",
        "app.whatsapp.app-secret=test-only-app-secret-0001",
        "app.whatsapp.config-id=7001001",
        "app.whatsapp.webhook-verify-token=test-only-verify-token",
        "app.whatsapp.token-key=q83vEjRWeJq83vEjRWeJq83vEjRWeJq83vEjRWeJAAA=",
        "app.whatsapp.test.phone-number-id=5550001",
        "app.whatsapp.test.waba-id=5550002",
        "app.whatsapp.test.token=EAAG-test-number-token"})
class CodexReviewA3bTest extends AstraTestBase {

    @Autowired private StubWhatsAppGateway stub;
    @Autowired private WhatsAppSettings settings;
    @Autowired private WhatsAppSender sender;
    @Autowired private WhatsAppService whatsApp;
    @Autowired private TransactionTemplate tx;

    @BeforeEach
    void clean() {
        stub.reset();
        jdbc.update("UPDATE whatsapp_connections SET status = 'DISCONNECTED' WHERE mode = 'TEST'");
        jdbc.update("UPDATE whatsapp_messages SET status = 'FAILED' WHERE status IN ('QUEUED', 'SENDING')");
    }

    private static String digits() {
        return String.valueOf(1_000_000_000L + ThreadLocalRandom.current().nextLong(8_000_000_000L));
    }

    private static String mobile() {
        return "9" + (100000000 + ThreadLocalRandom.current().nextInt(899999999));
    }

    private Customer customerWith(String name, String phone) {
        Customer c = newCustomer(firmA, name);
        jdbc.update("UPDATE customers SET phone = ? WHERE id = ?", phone, c.getId());
        return c;
    }

    private Map<String, Object> connection() {
        return jdbc.queryForMap("SELECT * FROM whatsapp_connections WHERE shop_id = ?", firmA.getId());
    }

    /** Firm A connects a number through Embedded Signup, and Meta approves its bill template. */
    private void connected() throws Exception {
        String waba = digits(), phoneNumberId = digits();
        stub.numbers.put(waba, List.of(phoneNumberId));
        assertStatus(call(owner, firmA, post("/api/v1/whatsapp/connect"),
                Map.of("code", "code-" + digits(), "wabaId", waba, "phoneNumberId", phoneNumberId)), 200);
        Map<String, Object> c = connection();
        byte[] bytes = json.writeValueAsBytes(Map.of("object", "whatsapp_business_account", "entry", List.of(Map.of(
                "id", c.get("waba_id"), "time", Instant.now().toEpochMilli(),
                "changes", List.of(Map.of("field", "message_template_status_update", "value", Map.of(
                        "event", "APPROVED", "message_template_id", c.get("template_id"),
                        "message_template_name", "munim_bill_v1", "message_template_language", "en",
                        "reason", "NONE", "message_template_category", "UTILITY")))))));
        assertStatus(mvc.perform(post("/api/v1/public/whatsapp/webhook").contentType(MediaType.APPLICATION_JSON)
                .header("X-Hub-Signature-256", settings.sign(bytes)).content(bytes)).andReturn(), 200);
    }

    /**
     * Finding 1 (P1): a bill waiting to go (queued, or for a retry) went to the number the customer had
     * when it was queued, even after the number was corrected.
     */
    @Test
    void f1_queuedBill_neverGoesToTheCustomersOldNumber() throws Exception {
        connected();
        // Nothing goes on its own: the one send is the queued one below.
        assertStatus(call(owner, firmA, put("/api/v1/whatsapp/settings"), Map.of("autoSend", false)), 200);
        String wrong = mobile(), right = mobile();
        Customer c = customerWith("Sharma", wrong);
        long productId = product(firmA, "Atta", 500, 50);
        long billId = dueBill(firmA, c.getId(), productId, 1).path("id").asLong();

        // Queued to the number the customer had then (as a retry or a late template send is).
        Long id = jdbc.queryForObject("""
                INSERT INTO whatsapp_messages (shop_id, bill_id, customer_id, phone_number_id, to_number, auto, trigger_kind,
                                               kind, status, attempts, created_at, updated_at)
                VALUES (?, ?, ?, ?, ?, false, 'MANUAL', 'TEMPLATE', 'QUEUED', 0, now(), now()) RETURNING id
                """, Long.class, firmA.getId(), billId, c.getId(), connection().get("phone_number_id"), "+91" + wrong);
        // The owner corrects the customer's number before it goes.
        jdbc.update("UPDATE customers SET phone = ? WHERE id = ?", right, c.getId());

        sender.sendDue();
        long until = System.currentTimeMillis() + 10_000;
        while (List.of("QUEUED", "SENDING").contains(jdbc.queryForObject("SELECT status FROM whatsapp_messages WHERE id = ?", String.class, id))) {
            if (System.currentTimeMillis() > until) throw new AssertionError("the queued send never settled");
            Thread.sleep(50);
        }
        log("F1", "sent to: " + stub.sent.stream().map(StubWhatsAppGateway.SentCall::to).toList()
                + " · status " + jdbc.queryForMap("SELECT status, error_text FROM whatsapp_messages WHERE id = ?", id));
        assertThat(stub.sent).noneMatch(s -> s.to().equals("+91" + wrong));
    }

    /**
     * Finding 2 (P1): a link made while the bill is being given to another customer survived the
     * change (whose delete of the bill's links ran first) and was shared to the old customer's number.
     * The change is played here by a transaction holding the bill's row lock, as BillService.update does.
     */
    @Test
    void f2_aLinkMadeDuringAChangeOfCustomer_isForTheNewCustomer() throws Exception {
        String phoneA = mobile(), phoneB = mobile();
        Customer a = customerWith("Old", phoneA);
        Customer b = customerWith("New", phoneB);
        long productId = product(firmA, "Atta", 500, 50);
        long billId = dueBill(firmA, a.getId(), productId, 1).path("id").asLong();

        CountDownLatch changing = new CountDownLatch(1);
        Thread change = new Thread(() -> tx.executeWithoutResult(s -> {
            jdbc.queryForList("SELECT id FROM bills WHERE id = ? FOR UPDATE", billId);
            jdbc.update("UPDATE bills SET customer_id = ? WHERE id = ?", b.getId(), billId);
            jdbc.update("DELETE FROM bill_share_links WHERE bill_id = ?", billId);
            changing.countDown();
            try {
                Thread.sleep(1500);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }));
        change.start();
        assertThat(changing.await(10, TimeUnit.SECONDS)).isTrue();
        WhatsAppService.Share share = whatsApp.share(firmA.getId(), billId, owner.getId(), null, true, "https://munim.test");
        change.join(10_000);

        Map<String, Object> links = new HashMap<>(jdbc.queryForMap("SELECT count(*) AS n FROM bill_share_links WHERE bill_id = ?", billId));
        log("F2", "shared to " + share.phone() + " (old " + phoneA + ", new " + phoneB + ") · links " + links.get("n"));
        assertThat(share.phone()).isEqualTo("91" + phoneB);
    }

    /**
     * Finding 3 (P2): a number connected without a PIN is registered with a random one; disconnecting
     * wiped it, so reconnecting the same number registered it with another PIN (Meta refuses that).
     */
    @Test
    void f3_reconnectingAfterDisconnect_registersWithTheSamePin() throws Exception {
        String waba = digits(), phoneNumberId = digits();
        stub.numbers.put(waba, List.of(phoneNumberId));
        Map<String, Object> req = Map.of("wabaId", waba, "phoneNumberId", phoneNumberId);
        Map<String, Object> first = new HashMap<>(req);
        first.put("code", "code-" + digits());
        assertStatus(call(owner, firmA, post("/api/v1/whatsapp/connect"), first), 200);
        assertStatus(call(owner, firmA, delete("/api/v1/whatsapp/connection")), 200);
        Map<String, Object> again = new HashMap<>(req);
        again.put("code", "code-" + digits());
        assertStatus(call(owner, firmA, post("/api/v1/whatsapp/connect"), again), 200);
        List<String> pins = stub.registered.stream().map(StubWhatsAppGateway.RegisterCall::pin).toList();
        log("F3", "registered with " + pins);
        assertThat(pins).hasSize(2);
        assertThat(pins.get(1)).isEqualTo(pins.get(0));
    }

    private void webhook(Map<String, Object> value) throws Exception {
        byte[] bytes = json.writeValueAsBytes(Map.of("object", "whatsapp_business_account", "entry", List.of(Map.of(
                "id", connection().get("waba_id"), "changes", List.of(Map.of("field", "messages", "value", value))))));
        assertStatus(mvc.perform(post("/api/v1/public/whatsapp/webhook").contentType(MediaType.APPLICATION_JSON)
                .header("X-Hub-Signature-256", settings.sign(bytes)).content(bytes)).andReturn(), 200);
    }

    private Map<String, Object> value() {
        Map<String, Object> value = new HashMap<>();
        value.put("messaging_product", "whatsapp");
        value.put("metadata", Map.of("display_phone_number", "919811122233", "phone_number_id", connection().get("phone_number_id")));
        return value;
    }

    /** The customer's message, written at {@code at}. */
    private void customerWrote(String waId, String text, Instant at) throws Exception {
        Map<String, Object> value = value();
        value.put("contacts", List.of(Map.of("profile", Map.of("name", "Sharma ji"), "wa_id", waId)));
        value.put("messages", List.of(Map.of("from", waId, "id", "wamid.IN" + digits(),
                "timestamp", String.valueOf(at.getEpochSecond()), "type", "text", "text", Map.of("body", text))));
        webhook(value);
    }

    /**
     * Finding 4 (P2): the customer wrote START and then STOP, but START's webhook came last: it undid the
     * newer STOP, and bills went to them again.
     */
    @Test
    void f4_aLateStart_neverUndoesANewerStop() throws Exception {
        connected();
        String phone = mobile();
        Customer c = customerWith("Sharma", phone);
        Instant now = Instant.now();
        customerWrote("91" + phone, "STOP", now);
        customerWrote("91" + phone, "START", now.minusSeconds(60));
        Object stoppedAt = jdbc.queryForObject("SELECT whatsapp_stopped_at FROM customers WHERE id = ?", Object.class, c.getId());
        Integer optOuts = jdbc.queryForObject("SELECT count(*) FROM whatsapp_opt_outs WHERE shop_id = ? AND wa_number = ?",
                Integer.class, firmA.getId(), "91" + phone);
        log("F4", "customer stopped at " + stoppedAt + " · number opt-outs " + optOuts);
        assertThat(stoppedAt).isNotNull();
        assertThat(optOuts).isEqualTo(1);
    }

    /**
     * F3 (second review, R3 P2): a STOP kept before 4 Nov 2026 holds when it came (10:05), not when it
     * was written (10:00). A START written at 10:03 and delivered now still resumes the bills.
     */
    @Test
    void f3_2_aStartAfterALegacyStop_resumesBills() throws Exception {
        connected();
        String phone = mobile();
        Customer c = customerWith("Sharma", phone);
        Instant came = Instant.now().minusSeconds(60);
        jdbc.update("UPDATE customers SET whatsapp_stopped_at = ? WHERE id = ?", java.sql.Timestamp.from(came), c.getId());
        jdbc.update("INSERT INTO whatsapp_opt_outs (shop_id, wa_number, stopped_at) VALUES (?, ?, ?)",
                firmA.getId(), "91" + phone, java.sql.Timestamp.from(came));
        customerWrote("91" + phone, "START", came.minusSeconds(120));
        Object stoppedAt = jdbc.queryForObject("SELECT whatsapp_stopped_at FROM customers WHERE id = ?", Object.class, c.getId());
        Integer optOuts = jdbc.queryForObject("SELECT count(*) FROM whatsapp_opt_outs WHERE shop_id = ? AND wa_number = ?",
                Integer.class, firmA.getId(), "91" + phone);
        log("F3-2", "customer stopped at " + stoppedAt + " · number opt-outs " + optOuts);
        assertThat(stoppedAt).as("customer's STOP undone").isNull();
        assertThat(optOuts).as("number's opt-out gone").isZero();
    }

    /**
     * Finding 6 (P2): a DELIVERED status read the message while a READ status was being saved, and
     * then wrote it back as DELIVERED. The READ is played by a transaction holding the message's row.
     */
    @Test
    void f6_aStaleDelivered_neverMovesAReadMessageBack() throws Exception {
        connected();
        Customer c = customerWith("Sharma", mobile());
        long productId = product(firmA, "Atta", 500, 50);
        assertStatus(call(owner, firmA, put("/api/v1/whatsapp/settings"), Map.of("autoSend", false)), 200);
        long billId = dueBill(firmA, c.getId(), productId, 1).path("id").asLong();
        String wamid = "wamid.OUT" + digits();
        Long id = jdbc.queryForObject("""
                INSERT INTO whatsapp_messages (shop_id, bill_id, customer_id, phone_number_id, to_number, wa_message_id, auto,
                                               trigger_kind, kind, status, attempts, sent_at, created_at, updated_at)
                VALUES (?, ?, ?, ?, ?, ?, false, 'MANUAL', 'TEMPLATE', 'SENT', 1, now(), now(), now()) RETURNING id
                """, Long.class, firmA.getId(), billId, c.getId(), connection().get("phone_number_id"), "+910000000000", wamid);

        CountDownLatch reading = new CountDownLatch(1);
        Thread read = new Thread(() -> tx.executeWithoutResult(s -> {
            jdbc.queryForList("SELECT id FROM whatsapp_messages WHERE id = ? FOR UPDATE", id);
            jdbc.update("UPDATE whatsapp_messages SET status = 'READ', delivered_at = now(), read_at = now() WHERE id = ?", id);
            reading.countDown();
            try {
                Thread.sleep(1500);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }));
        read.start();
        assertThat(reading.await(10, TimeUnit.SECONDS)).isTrue();
        Map<String, Object> value = value();
        value.put("statuses", List.of(Map.of("id", wamid, "status", "delivered",
                "timestamp", String.valueOf(Instant.now().getEpochSecond()), "recipient_id", "910000000000")));
        webhook(value);
        read.join(10_000);

        String status = jdbc.queryForObject("SELECT status FROM whatsapp_messages WHERE id = ?", String.class, id);
        log("F6", "status after READ and a stale DELIVERED: " + status);
        assertThat(status).isEqualTo("READ");
    }
}
