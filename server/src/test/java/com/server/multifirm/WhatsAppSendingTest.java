package com.server.multifirm;

import tools.jackson.databind.JsonNode;
import com.server.StubWhatsAppGateway;
import com.server.model.FirmRole;
import com.server.model.Shop;
import com.server.model.User;
import com.server.security.AccessCache;
import com.server.security.Permission;
import com.server.security.UserPrincipal;
import com.server.service.WhatsAppSender;
import com.server.whatsapp.WhatsAppException;
import com.server.whatsapp.WhatsAppSettings;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MvcResult;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.BooleanSupplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

/**
 * Bills on WhatsApp from the firm's own number (30 Oct 2026): Meta's Cloud API with Munim as a Tech
 * Provider. Meta is never called: {@link StubWhatsAppGateway} answers for it. Made-up keys only.
 * <p>
 * Bills go to every customer with a 10-digit mobile: there's no opt-in (owner, 30 Oct 2026). Only the
 * customer's STOP stops them, until they reply START.
 * <p>
 * Owner O owns firms A and B, P owns C; S is a Cashier in A; M is a Cashier in A and a Manager in B.
 * Expiry is enforced, as in production.
 */
@TestPropertySource(properties = {
        "app.subscriptions.enforce-expiry=true",
        "app.whatsapp.app-id=" + WhatsAppSendingTest.APP_ID,
        "app.whatsapp.app-secret=" + WhatsAppSendingTest.APP_SECRET,
        "app.whatsapp.config-id=7001001",
        "app.whatsapp.webhook-verify-token=" + WhatsAppSendingTest.VERIFY_TOKEN,
        "app.whatsapp.token-key=" + WhatsAppSendingTest.TOKEN_KEY,
        "app.whatsapp.test.phone-number-id=" + WhatsAppSendingTest.TEST_NUMBER,
        "app.whatsapp.test.waba-id=5550002",
        "app.whatsapp.test.token=" + WhatsAppSendingTest.TEST_TOKEN})
class WhatsAppSendingTest extends VerifyFixtures {

    static final String APP_ID = "1234500001";
    static final String APP_SECRET = "test-only-app-secret-0001";
    static final String VERIFY_TOKEN = "test-only-verify-token";
    /** 32 bytes, Base64: made up for these tests. */
    static final String TOKEN_KEY = "q83vEjRWeJq83vEjRWeJq83vEjRWeJq83vEjRWeJAAA=";
    static final String TEST_NUMBER = "5550001";
    static final String TEST_TOKEN = "EAAG-test-number-token";

    @Autowired private StubWhatsAppGateway stub;
    @Autowired private WhatsAppSettings settings;
    @Autowired private WhatsAppSender sender;
    @Autowired private AccessCache accessCache;

    private long product;
    private String mobile;

    @BeforeEach
    void setUp() throws Exception {
        stub.reset();
        // Meta's test number is one firm's at a time; tests start with nobody on it. Sends an earlier
        // test (or run) left waiting would be sent through this test's stub: they're closed first.
        jdbc.update("UPDATE whatsapp_connections SET status = 'DISCONNECTED' WHERE mode = 'TEST'");
        jdbc.update("UPDATE whatsapp_messages SET status = 'FAILED' WHERE status IN ('QUEUED', 'SENDING')");
        product = product(firmA, "Atta", 400, 500, null);
        mobile = "9" + (100000000 + ThreadLocalRandom.current().nextInt(899999999));
        jdbc.update("UPDATE customers SET phone = ? WHERE id = ?", mobile, customerA.getId());
    }

    // ───────────────────────────────────────────────────────────── helpers ──

    private static String digits() {
        return String.valueOf(1_000_000_000L + ThreadLocalRandom.current().nextLong(8_000_000_000L));
    }

    /** Meta's sign-up made this number in this WhatsApp account (the business token reads it there). */
    private void signedUp(String waba, String phone) {
        stub.numbers.merge(waba, List.of(phone), (a, b) -> java.util.stream.Stream.concat(a.stream(), b.stream()).toList());
    }

    /** The firm connects its own number through Embedded Signup (as the browser would post it). */
    private JsonNode connect(Shop firm, Map<String, Object> extra) throws Exception {
        Map<String, Object> req = new HashMap<>(Map.of("code", "code-" + digits(), "wabaId", digits(), "phoneNumberId", digits()));
        req.putAll(extra);
        signedUp((String) req.get("wabaId"), (String) req.get("phoneNumberId"));
        MvcResult r = call(owner, firm, post("/api/v1/whatsapp/connect"), req);
        assertStatus(r, 200);
        return body(r);
    }

    private Map<String, Object> connection(Shop firm) {
        return jdbc.queryForMap("SELECT * FROM whatsapp_connections WHERE shop_id = ?", firm.getId());
    }

    /**
     * Meta approved the firm's bill template (its webhook). The event's time is now: the server handles
     * each event once, and Meta's test number keeps one WhatsApp account across tests and runs, so a
     * fixed time could match an event an earlier run left in the test database and be passed over.
     */
    private void approveTemplate(Shop firm) throws Exception {
        Map<String, Object> c = connection(firm);
        webhook(Map.of("object", "whatsapp_business_account", "entry", List.of(Map.of("id", c.get("waba_id"), "time", Instant.now().toEpochMilli(),
                "changes", List.of(Map.of("field", "message_template_status_update", "value", Map.of(
                        "event", "APPROVED", "message_template_id", c.get("template_id"),
                        "message_template_name", "munim_bill_v1", "message_template_language", "en",
                        "reason", "NONE", "message_template_category", "UTILITY")))))), 200);
    }

    /** When the customer replied STOP (null: bills go to them). */
    private Object stoppedAt(long customerId) {
        return jdbc.queryForObject("SELECT whatsapp_stopped_at FROM customers WHERE id = ?", Object.class, customerId);
    }

    /** The template's one-tap Stop button, as Meta delivers the tap. */
    private void tapsStop(Shop firm) throws Exception {
        Map<String, Object> value = messagesValue(firm);
        value.put("messages", List.of(Map.of("from", "91" + mobile, "id", "wamid.BTN" + digits(),
                "timestamp", String.valueOf(Instant.now().getEpochSecond()), "type", "button",
                "button", Map.of("payload", "Stop WhatsApp bills", "text", "Stop WhatsApp bills"))));
        webhookValue(firm, value);
    }

    /** A signed webhook delivery, as Meta sends it. */
    private MvcResult webhook(Object payload, int expected) throws Exception {
        byte[] bytes = json.writeValueAsBytes(payload);
        MvcResult r = mvc.perform(post("/api/v1/public/whatsapp/webhook").contentType(MediaType.APPLICATION_JSON)
                .header("X-Hub-Signature-256", settings.sign(bytes)).content(bytes)).andReturn();
        assertStatus(r, expected);
        return r;
    }

    private Map<String, Object> messagesValue(Shop firm) {
        Map<String, Object> c = connection(firm);
        Map<String, Object> value = new HashMap<>();
        value.put("messaging_product", "whatsapp");
        value.put("metadata", Map.of("display_phone_number", "919811122233", "phone_number_id", c.get("phone_number_id")));
        return value;
    }

    private void webhookValue(Shop firm, Map<String, Object> value) throws Exception {
        webhook(Map.of("object", "whatsapp_business_account", "entry", List.of(Map.of("id", connection(firm).get("waba_id"),
                "changes", List.of(Map.of("field", "messages", "value", value))))), 200);
    }

    /** The customer writes to the firm's number. */
    private void customerWrites(Shop firm, String waId, String text) throws Exception {
        Map<String, Object> value = messagesValue(firm);
        value.put("contacts", List.of(Map.of("profile", Map.of("name", "Sharma ji"), "wa_id", waId)));
        value.put("messages", List.of(Map.of("from", waId, "id", "wamid.IN" + digits(),
                "timestamp", String.valueOf(Instant.now().getEpochSecond()), "type", "text", "text", Map.of("body", text))));
        webhookValue(firm, value);
    }

    private void status(Shop firm, String waMessageId, String status, Map<String, Object> extra) throws Exception {
        Map<String, Object> s = new HashMap<>(Map.of("id", waMessageId, "status", status,
                "timestamp", String.valueOf(Instant.now().getEpochSecond()), "recipient_id", "91" + mobile));
        s.putAll(extra);
        Map<String, Object> value = messagesValue(firm);
        value.put("statuses", List.of(s));
        webhookValue(firm, value);
    }

    private long bill(Shop firm, long customerId) throws Exception {
        return dueBill(firm, customerId, product, 2).path("id").asLong();
    }

    private List<Map<String, Object>> sends(long billId) {
        return jdbc.queryForList("SELECT * FROM whatsapp_messages WHERE bill_id = ? ORDER BY id", billId);
    }

    /** {@code u} working in firm A with BILLS_VIEW alone. */
    private UsernamePasswordAuthenticationToken billsViewOnly(User u) {
        return new UsernamePasswordAuthenticationToken(new UserPrincipal(u.getId(), firmA.getId(), "INVENTORY_MANAGER", false), null,
                List.of(new SimpleGrantedAuthority(Permission.FIRM_MEMBER.name()), new SimpleGrantedAuthority("ROLE_INVENTORY_MANAGER"),
                        new SimpleGrantedAuthority(Permission.BILLS_VIEW.name())));
    }

    private static void await(String what, BooleanSupplier done) throws InterruptedException {
        long until = System.currentTimeMillis() + 10_000;
        while (!done.getAsBoolean()) {
            if (System.currentTimeMillis() > until) throw new AssertionError("Timed out waiting for: " + what);
            Thread.sleep(50);
        }
    }

    /** Waits for the bill's last send to settle (not queued or sending any more), and returns it. */
    private Map<String, Object> settled(long billId) throws InterruptedException {
        await("a send of bill " + billId, () -> sends(billId).stream().anyMatch(m -> !List.of("QUEUED", "SENDING").contains((String) m.get("status"))));
        List<Map<String, Object>> all = sends(billId);
        return all.get(all.size() - 1);
    }

    /** Nothing is sent for the bill (given the sender a moment to try). */
    private void nothingSent(long billId) throws InterruptedException {
        Thread.sleep(700);
        assertThat(sends(billId)).isEmpty();
    }

    private List<Map<String, Object>> entries(Shop firm, String action, Long entityId) {
        return jdbc.queryForList("SELECT * FROM audit_log WHERE shop_id = ? AND action = ?"
                + (entityId != null ? " AND entity_id = " + entityId : "") + " ORDER BY id DESC", firm.getId(), action);
    }

    // ─────────────────────────────────────────────────────────────── off ──

    /**
     * No keys on the server (the default): everything is off, nothing breaks, bills are shared as
     * before. Its own server (a context without the keys); its calls go through that one's MockMvc.
     */
    @Nested
    @TestPropertySource(properties = {"app.whatsapp.app-id=", "app.whatsapp.app-secret=", "app.whatsapp.config-id=",
            "app.whatsapp.webhook-verify-token=", "app.whatsapp.token-key=", "app.whatsapp.test.phone-number-id=",
            "app.whatsapp.test.waba-id=", "app.whatsapp.test.token="})
    class WithoutKeys {

        @Autowired private WhatsAppSettings offSettings;
        @Autowired private org.springframework.test.web.servlet.MockMvc offMvc;

        private MvcResult off(org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder req, Object body) throws Exception {
            req = as(owner, firmA, req);
            if (body != null) req.content(json.writeValueAsString(body));
            return offMvc.perform(req).andReturn();
        }

        @Test
        void everythingIsOff_andBillsStillSave() throws Exception {
            assertThat(offSettings.enabled()).isFalse();
            assertThat(offSettings.webhookEnabled()).isFalse();
            // The profile says it's off: the app then shows nothing about it and never asks for the view below.
            assertThat(body(off(get("/api/v1/auth/me"), null)).path("features").path("whatsapp").asBoolean()).isFalse();
            JsonNode view = body(off(get("/api/v1/whatsapp"), null));
            assertThat(view.path("available").asBoolean()).isFalse();
            assertThat(view.path("signup").isNull()).isTrue();
            assertThat(view.path("connection").isNull()).isTrue();
            MvcResult refused = off(post("/api/v1/whatsapp/connect"), Map.of("code", "abc"));
            assertStatus(refused, 400);
            assertThat(body(refused).path("error").asString()).contains("isn't set up");
            assertStatus(off(post("/api/v1/whatsapp/connect-test"), null), 400);

            MvcResult made = off(post("/api/v1/bills"), Map.of("customerId", customerA.getId(),
                    "items", List.of(Map.of("productId", product, "quantity", 1)), "paidAmount", 0));
            assertStatus(made, 201);
            long b = body(made).path("id").asLong();
            nothingSent(b);
            JsonNode panel = body(off(get("/api/v1/bills/" + b + "/whatsapp"), null));
            assertThat(panel.path("state").asString()).isEqualTo("NOT_SET_UP");
            assertThat(panel.path("canSend").asBoolean()).isFalse();
            assertStatus(off(post("/api/v1/bills/" + b + "/whatsapp/deliver"), null), 400);
            // The old share still works.
            assertStatus(off(post("/api/v1/bills/" + b + "/whatsapp/send"), Map.of()), 200);
            // Webhooks are refused until they can be checked.
            byte[] bytes = "{\"object\":\"whatsapp_business_account\"}".getBytes(StandardCharsets.UTF_8);
            assertStatus(offMvc.perform(post("/api/v1/public/whatsapp/webhook").contentType(MediaType.APPLICATION_JSON)
                    .header("X-Hub-Signature-256", "sha256=00").content(bytes)).andReturn(), 503);
        }
    }

    // ────────────────────────────────────────────────────────── connecting ──

    @Test
    void connecting_storesTheIdsAndAnEncryptedToken_andMakesTheTemplateAndQrCode() throws Exception {
        // Set up on the server: the profile says so (Settings → WhatsApp shows), to everyone who signs in.
        assertThat(body(call(owner, firmA, get("/api/v1/auth/me"))).path("features").path("whatsapp").asBoolean()).isTrue();
        assertThat(body(call(cashier, firmA, get("/api/v1/auth/me"))).path("features").path("whatsapp").asBoolean()).isTrue();
        String code = "code-" + digits(), waba = digits(), phone = digits();
        signedUp(waba, phone);
        MvcResult r = call(owner, firmA, post("/api/v1/whatsapp/connect"), Map.of("code", code, "wabaId", waba, "phoneNumberId", phone));
        assertStatus(r, 200);
        String token = "EAAG-business-token-" + code;
        assertThat(r.getResponse().getContentAsString()).doesNotContain(token).doesNotContain(APP_SECRET);
        JsonNode c = body(r).path("connection");
        assertThat(c.path("mode").asString()).isEqualTo("LIVE");
        assertThat(c.path("status").asString()).isEqualTo("CONNECTED");
        assertThat(c.path("displayNumber").asString()).isEqualTo("+91 98111 22233");
        assertThat(c.path("verifiedName").asString()).isEqualTo("Stub Traders");
        assertThat(c.path("qualityRating").asString()).isEqualTo("GREEN");
        assertThat(c.path("limit").asString()).isEqualTo("250 customers a day");
        assertThat(c.path("verified").asBoolean()).isFalse();
        assertThat(c.path("templateStatus").asString()).isEqualTo("PENDING");
        assertThat(c.path("templateCategory").asString()).isEqualTo("UTILITY");
        assertThat(c.path("autoSend").asBoolean()).isTrue();
        assertThat(c.path("qrLink").asString()).startsWith("https://wa.me/message/");
        assertThat(c.path("qrImage").asString()).startsWith("data:image/png;base64,");

        // The code was exchanged; the account subscribed; the number registered with a 6-digit PIN.
        assertThat(stub.exchanged).containsExactly(code);
        assertThat(stub.subscribed).containsExactly(waba);
        assertThat(stub.registered).hasSize(1);
        String pin = stub.registered.get(0).pin();
        assertThat(pin).matches("\\d{6}");
        assertThat(c.path("pin").asString()).isEqualTo(pin);

        // Stored: the ids as they are, the token and PIN encrypted (never in the clear).
        Map<String, Object> row = connection(firmA);
        assertThat(row.get("waba_id")).isEqualTo(waba);
        assertThat(row.get("phone_number_id")).isEqualTo(phone);
        String tokenEnc = (String) row.get("token_enc");
        assertThat(tokenEnc).startsWith("v1:").doesNotContain(token).doesNotContain("business-token");
        assertThat(settings.decrypt(tokenEnc)).isEqualTo(token);
        assertThat((String) row.get("pin_enc")).startsWith("v1:").doesNotContain(pin);
        assertThat(settings.decrypt((String) row.get("pin_enc"))).isEqualTo(pin);
        assertThat((byte[]) row.get("qr_image")).isEqualTo(StubWhatsAppGateway.PNG);

        // The bill template: a UTILITY template with the PDF as a DOCUMENT header, never starting or
        // ending with a value, and Reply STOP in its footer with a Stop button.
        assertThat(stub.templatesCreated).hasSize(1);
        var t = stub.templatesCreated.get(0);
        assertThat(t.category()).isEqualTo("UTILITY");
        assertThat(t.headerHandle()).startsWith("4::sample-");
        assertThat(t.body()).contains("{{1}}", "{{5}}").doesNotStartWith("{{").doesNotEndWith("}}");
        assertThat(t.bodyExamples()).hasSize(5);
        assertThat(t.footer()).contains("STOP");
        assertThat(t.quickReplies()).containsExactly("Stop WhatsApp bills");
        assertThat(stub.qrsCreated).containsExactly("Send my bills");

        // Connecting again while connected is refused; the same number in another firm too.
        assertStatus(call(owner, firmA, post("/api/v1/whatsapp/connect"), Map.of("code", "x", "wabaId", waba, "phoneNumberId", phone)), 409);
        assertStatus(call(owner, firmB, post("/api/v1/whatsapp/connect"), Map.of("code", "y", "wabaId", waba, "phoneNumberId", phone)), 409);

        // A template Meta files as MARKETING is shown as such.
        stub.newTemplateCategory = "MARKETING";
        JsonNode b = connect(firmB, Map.of()).path("connection");
        assertThat(b.path("templateCategory").asString()).isEqualTo("MARKETING");
    }

    @Test
    void connecting_aBusinessAppNumber_skipsRegistering_andSyncsOnce() throws Exception {
        JsonNode c = connect(firmA, Map.of("coexistence", true)).path("connection");
        assertThat(c.path("coexistence").asBoolean()).isTrue();
        assertThat(stub.registered).isEmpty();
        assertThat(stub.synced).containsExactly("smb_app_state_sync", "history");
        assertThat(connection(firmA).get("pin_enc")).isNull();
    }

    @Test
    void eachFailingStep_isNamedInPlainWords() throws Exception {
        stub.fail("exchange", 100);
        MvcResult r = call(owner, firmA, post("/api/v1/whatsapp/connect"), Map.of("code", "old", "wabaId", digits(), "phoneNumberId", digits()));
        assertStatus(r, 400);
        assertThat(body(r).path("error").asString()).contains("step 1 of 5", "30 seconds");

        stub.fail("register", 133005);
        String waba = digits(), phone = digits();
        signedUp(waba, phone);
        r = call(owner, firmA, post("/api/v1/whatsapp/connect"), Map.of("code", "c2", "wabaId", waba, "phoneNumberId", phone));
        assertStatus(r, 400);
        assertThat(body(r).path("error").asString()).contains("step 4 of 5", "PIN");
        assertThat(jdbc.queryForList("SELECT 1 FROM whatsapp_connections WHERE shop_id = ? AND status = 'CONNECTED'", firmA.getId())).isEmpty();

        // The owner's own PIN is used when given.
        connect(firmA, Map.of("pin", "246810"));
        assertThat(stub.registered.get(stub.registered.size() - 1).pin()).isEqualTo("246810");

        // A template Meta won't make doesn't stop the connection: it says so and can be asked again.
        stub.fail("createTemplate", 2388019);
        JsonNode c = connect(firmB, Map.of()).path("connection");
        assertThat(c.path("status").asString()).isEqualTo("CONNECTED");
        assertThat(c.path("templateStatus").asString()).isEqualTo("NOT_CREATED");
        assertThat(c.path("templateReason").asString()).contains("too many templates");
        JsonNode again = body(call(owner, firmB, post("/api/v1/whatsapp/template")));
        assertThat(again.path("connection").path("templateStatus").asString()).isEqualTo("PENDING");
    }

    @Test
    void disconnecting_stopsSending_andWipesTheToken() throws Exception {
        connect(firmA, Map.of());
        approveTemplate(firmA);
        JsonNode view = body(call(owner, firmA, delete("/api/v1/whatsapp/connection")));
        assertThat(view.path("connection").isNull()).isTrue();
        Map<String, Object> row = connection(firmA);
        assertThat(row.get("status")).isEqualTo("DISCONNECTED");
        assertThat(row.get("token_enc")).isNull();
        assertThat(row.get("qr_link")).isNull();
        nothingSent(bill(firmA, customerA.getId()));
    }

    // ────────────────────────────────────────────────────────── auto-send ──

    @Test
    void aSavedBill_goesAutomatically_toEveryCustomerWithAMobile_noOptInNeeded() throws Exception {
        // Not connected: nothing.
        nothingSent(bill(firmA, customerA.getId()));

        connect(firmA, Map.of());
        approveTemplate(firmA);
        // Connected: it goes. Nobody was asked first, and the customer has no opt-in to set.
        long sent = bill(firmA, customerA.getId());
        assertThat(settled(sent).get("status")).isEqualTo("SENT");
        assertThat(stub.lastSent().to()).isEqualTo("+91" + mobile);
        JsonNode cust = body(call(owner, firmA, GET("/api/v1/customers/" + customerA.getId())));
        assertThat(cust.has("whatsappOptIn")).isFalse();

        // Any other customer with a 10-digit mobile: it goes to them too.
        long other = newCustomer(firmA, "Gupta").getId();
        String otherMobile = "9" + (100000000 + ThreadLocalRandom.current().nextInt(899999999));
        jdbc.update("UPDATE customers SET phone = ? WHERE id = ?", otherMobile, other);
        assertThat(settled(bill(firmA, other)).get("status")).isEqualTo("SENT");
        assertThat(stub.lastSent().to()).isEqualTo("+91" + otherMobile);

        // No mobile: nothing, and the panel says why.
        long noPhone = newCustomer(firmA, "Walk").getId();
        long walkIn = bill(firmA, noPhone);
        nothingSent(walkIn);
        JsonNode panel = body(call(owner, firmA, GET("/api/v1/bills/" + walkIn + "/whatsapp")));
        assertThat(panel.path("canSend").asBoolean()).isFalse();
        assertThat(panel.path("stopped").asBoolean()).isFalse();
        assertThat(panel.path("cannotSend").asString()).contains("no 10-digit mobile");
        // A number that isn't a 10-digit mobile: nothing either.
        jdbc.update("UPDATE customers SET phone = ? WHERE id = ?", "12345", noPhone);
        nothingSent(bill(firmA, noPhone));

        // Automatic sending switched off: nothing (and the change is logged).
        assertStatus(call(owner, firmA, put("/api/v1/whatsapp/settings"), Map.of("autoSend", false)), 200);
        nothingSent(bill(firmA, customerA.getId()));
        Map<String, Object> changed = entries(firmA, "WHATSAPP_SETTINGS_CHANGED", firmA.getId()).get(0);
        assertThat((String) changed.get("changes")).contains("Send bills automatically", "On", "Off");
    }

    @Test
    void insideTheWindow_thePdfGoesFreeForm_outsideIt_theTemplate() throws Exception {
        connect(firmA, Map.of());
        approveTemplate(firmA);

        // The customer hasn't written: the bill template with the PDF as its header.
        long b1 = bill(firmA, customerA.getId());
        Map<String, Object> m1 = settled(b1);
        assertThat(m1.get("kind")).isEqualTo("TEMPLATE");
        StubWhatsAppGateway.SentCall t = stub.lastSent();
        assertThat(t.kind()).isEqualTo("template");
        assertThat(t.template()).isEqualTo("munim_bill_v1");
        String number = jdbc.queryForObject("SELECT bill_number FROM bills WHERE id = ?", String.class, b1);
        assertThat(t.values()).containsExactly(customerA.getName(), number, firmA.getName(), "Rs. 800.00", "Rs. 800.00");
        assertThat(t.fileName()).isEqualTo("Bill-" + number.replaceAll("[^A-Za-z0-9-]", "-") + ".pdf");
        assertThat(new String(stub.uploads.get(stub.uploads.size() - 1), 0, 5, StandardCharsets.US_ASCII)).isEqualTo("%PDF-");

        // They write (the firm's "Send my bills" QR code): the window opens, and the next bill goes in their chat.
        customerWrites(firmA, "91" + mobile, "Hello");
        long b2 = bill(firmA, customerA.getId());
        Map<String, Object> m2 = settled(b2);
        assertThat(m2.get("kind")).isEqualTo("DOCUMENT");
        StubWhatsAppGateway.SentCall d = stub.lastSent();
        assertThat(d.kind()).isEqualTo("document");
        assertThat(d.caption()).contains(firmA.getName(), "Total: Rs. 800.00", "Reply STOP");
        assertThat(d.fileName()).endsWith(".pdf");

        // Meta says the window closed after all (131047): the template, at once.
        stub.fail("document", 131047);
        long b3 = bill(firmA, customerA.getId());
        Map<String, Object> m3 = settled(b3);
        assertThat(m3.get("status")).isEqualTo("SENT");
        assertThat(m3.get("kind")).isEqualTo("TEMPLATE");

        // The panel says the window is open, and shows each send.
        JsonNode panel = body(call(cashier, firmA, GET("/api/v1/bills/" + b2 + "/whatsapp")));
        assertThat(panel.path("windowOpen").asBoolean()).isTrue();
        assertThat(panel.path("messages").get(0).path("kind").asString()).isEqualTo("DOCUMENT");
        // Bills don't print the "Send my bills" QR code (owner, 22 Nov 2026): the panel no longer carries it.
        assertThat(panel.has("qrLink")).isFalse();
        assertThat(panel.has("qrImage")).isFalse();
    }

    /**
     * Owner, 22 Nov 2026: no "Send my bills" QR code on any bill. A firm with its number connected (and
     * the QR code made, shown in Settings) gets bills with no QR block, no wa.me link and no image: the
     * PDF the Bills page downloads (the bill's link and Print serve the same file) and the one sent on WhatsApp.
     */
    @Test
    void aConnectedFirmsBills_printNoWhatsAppQrCode() throws Exception {
        connect(firmA, Map.of());
        approveTemplate(firmA);
        // The firm has the QR code and link: Settings → WhatsApp still shows them to the owner.
        JsonNode c = body(call(owner, firmA, GET("/api/v1/whatsapp"))).path("connection");
        assertThat(c.path("qrLink").asString()).startsWith("https://wa.me/message/");
        assertThat(c.path("qrImage").asString()).startsWith("data:image/png;base64,");

        long b = bill(firmA, customerA.getId());
        assertThat(settled(b).get("status")).isEqualTo("SENT");
        byte[] sentOnWhatsApp = stub.uploads.get(stub.uploads.size() - 1);
        MvcResult r = call(owner, firmA, GET("/api/v1/bills/" + b + "/pdf"));
        assertStatus(r, 200);
        byte[] downloaded = r.getResponse().getContentAsByteArray();
        for (byte[] pdf : List.of(downloaded, sentOnWhatsApp)) {
            try (org.apache.pdfbox.pdmodel.PDDocument doc = org.apache.pdfbox.Loader.loadPDF(pdf)) {
                String text = new org.apache.pdfbox.text.PDFTextStripper().getText(doc).replaceAll("\\s+", " ");
                assertThat(text).contains(firmA.getName(), "Balance due")
                        .doesNotContain("Get your bills on WhatsApp", "Scan this code", "wa.me", "Reply STOP any time");
                // No image anywhere (the firm has no logo): the QR code isn't drawn either.
                for (org.apache.pdfbox.pdmodel.PDPage page : doc.getPages()) {
                    assertThat(page.getResources().getXObjectNames()).isEmpty();
                }
            }
        }
    }

    @Test
    void aBill_isNeverSentTwiceAutomatically() throws Exception {
        connect(firmA, Map.of());
        approveTemplate(firmA);
        Map<String, Object> req = new HashMap<>();
        req.put("customerId", customerA.getId());
        req.put("items", List.of(Map.of("productId", product, "quantity", 1)));
        req.put("paidAmount", 0);
        req.put("clientRequestId", "retry-" + digits());
        long b = body(call(owner, firmA, post("/api/v1/bills"), req)).path("id").asLong();
        // The same save retried, and the trigger fired again: still one send.
        assertStatus(call(owner, firmA, post("/api/v1/bills"), req), 201);
        sender.billSaved(firmA.getId(), b);
        sender.billSaved(firmA.getId(), b);
        settled(b);
        Thread.sleep(700);
        assertThat(sends(b)).hasSize(1);
        assertThat(stub.sent.stream().filter(s -> s.values() != null && s.values().contains(
                jdbc.queryForObject("SELECT bill_number FROM bills WHERE id = ?", String.class, b))).count()).isEqualTo(1);
        // By hand it can go again (a new row each time).
        JsonNode again = body(call(owner, firmA, post("/api/v1/bills/" + b + "/whatsapp/deliver")));
        assertThat(again.path("messages")).hasSize(2);
        assertThat(again.path("messages").get(0).path("by").asString()).isEqualTo(owner.getName());
    }

    @Test
    void aWhatsAppFailure_neverFailsTheBill() throws Exception {
        connect(firmA, Map.of());
        approveTemplate(firmA);

        // Meta refuses for good (not on WhatsApp): the bill is saved; the send fails in plain words.
        stub.fail("template", 131026);
        long b = bill(firmA, customerA.getId());
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM bills WHERE id = ?", Integer.class, b)).isEqualTo(1);
        Map<String, Object> m = settled(b);
        assertThat(m.get("status")).isEqualTo("FAILED");
        assertThat((String) m.get("error_text")).contains("isn't on WhatsApp");
        Map<String, Object> failed = entries(firmA, "BILL_WHATSAPP_FAILED", b).get(0);
        assertThat(failed.get("actor_name")).isEqualTo(WhatsAppSender.AUTO_ACTOR);
        JsonNode panel = body(call(owner, firmA, GET("/api/v1/bills/" + b + "/whatsapp")));
        assertThat(panel.path("messages").get(0).path("status").asString()).isEqualTo("FAILED");
        assertThat(panel.path("canSend").asBoolean()).isTrue();

        // Meta is busy (130429): tried again later, then sent.
        stub.fail("template", 130429);
        long b2 = bill(firmA, customerA.getId());
        await("the retry to be queued", () -> sends(b2).stream().anyMatch(x -> x.get("next_attempt_at") != null));
        Map<String, Object> queued = sends(b2).get(0);
        assertThat(queued.get("status")).isEqualTo("QUEUED");
        assertThat((String) queued.get("error_text")).contains("busy");
        jdbc.update("UPDATE whatsapp_messages SET next_attempt_at = now() - interval '1 second' WHERE bill_id = ?", b2);
        sender.sendDue();
        assertThat(settled(b2).get("status")).isEqualTo("SENT");

        // The template isn't approved yet and the customer hasn't written: failed with why, nothing sent.
        jdbc.update("UPDATE whatsapp_connections SET template_status = 'PENDING' WHERE shop_id = ?", firmA.getId());
        int before = stub.sent.size();
        long b3 = bill(firmA, customerA.getId());
        assertThat((String) settled(b3).get("error_text")).contains("waiting for Meta's approval");
        assertThat(stub.sent).hasSize(before);

        // A revoked token (190): the firm is asked to reconnect, and sending stops.
        jdbc.update("UPDATE whatsapp_connections SET template_status = 'APPROVED' WHERE shop_id = ?", firmA.getId());
        stub.fail("upload", 190);
        long b4 = bill(firmA, customerA.getId());
        assertThat((String) settled(b4).get("error_text")).contains("Reconnect");
        // The send is saved as failed first, the connection marked just after (a step of its own):
        // waited for, as a slower machine (CI, 22 Nov 2026) can look in between.
        await("the connection to need reconnecting", () -> "NEEDS_RECONNECT".equals(connection(firmA).get("status")));
        JsonNode settingsView = body(call(owner, firmA, GET("/api/v1/whatsapp")));
        assertThat(settingsView.path("connection").path("status").asString()).isEqualTo("NEEDS_RECONNECT");
        assertThat(settingsView.path("connection").path("problem").asString()).contains("Reconnect");
        nothingSent(bill(firmA, customerA.getId()));
    }

    // ──────────────────────────────────────────────────────────── webhook ──

    @Test
    void theWebhook_refusesABadSignature_andAnswersMetasChallenge() throws Exception {
        connect(firmA, Map.of());
        byte[] bytes = json.writeValueAsBytes(Map.of("object", "whatsapp_business_account", "entry", List.of()));
        assertStatus(mvc.perform(post("/api/v1/public/whatsapp/webhook").contentType(MediaType.APPLICATION_JSON)
                .header("X-Hub-Signature-256", "sha256=" + "ab".repeat(32)).content(bytes)).andReturn(), 400);
        assertStatus(mvc.perform(post("/api/v1/public/whatsapp/webhook").contentType(MediaType.APPLICATION_JSON)
                .content(bytes)).andReturn(), 400);
        // Signed over other bytes: refused.
        byte[] other = json.writeValueAsBytes(Map.of("object", "whatsapp_business_account"));
        assertStatus(mvc.perform(post("/api/v1/public/whatsapp/webhook").contentType(MediaType.APPLICATION_JSON)
                .header("X-Hub-Signature-256", settings.sign(other)).content(bytes)).andReturn(), 400);
        webhook(Map.of("object", "whatsapp_business_account", "entry", List.of()), 200);

        MvcResult ok = mvc.perform(get("/api/v1/public/whatsapp/webhook").param("hub.mode", "subscribe")
                .param("hub.verify_token", VERIFY_TOKEN).param("hub.challenge", "1158201444")).andReturn();
        assertStatus(ok, 200);
        assertThat(ok.getResponse().getContentAsString()).isEqualTo("1158201444");
        assertStatus(mvc.perform(get("/api/v1/public/whatsapp/webhook").param("hub.mode", "subscribe")
                .param("hub.verify_token", "wrong").param("hub.challenge", "1")).andReturn(), 403);
    }

    @Test
    void statuses_moveTheBillOn_neverBack_andAreHandledOnce() throws Exception {
        connect(firmA, Map.of());
        approveTemplate(firmA);
        long b = bill(firmA, customerA.getId());
        String wamid = (String) settled(b).get("wa_message_id");
        assertThat(wamid).startsWith("wamid.STUB");

        status(firmA, wamid, "sent", Map.of("pricing", Map.of("billable", true, "pricing_model", "PMP", "type", "regular", "category", "utility")));
        status(firmA, wamid, "delivered", Map.of());
        status(firmA, wamid, "delivered", Map.of()); // a repeat: handled once
        Map<String, Object> m = sends(b).get(0);
        assertThat(m.get("status")).isEqualTo("DELIVERED");
        assertThat(m.get("delivered_at")).isNotNull();
        assertThat(m.get("pricing_category")).isEqualTo("utility");
        assertThat(m.get("pricing_type")).isEqualTo("regular");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM whatsapp_events WHERE event_key = ?", Integer.class,
                "st:" + wamid + ":delivered")).isEqualTo(1);

        status(firmA, wamid, "read", Map.of());
        status(firmA, wamid, "sent", Map.of()); // late: never undoes "read"
        JsonNode panel = body(call(cashier, firmA, GET("/api/v1/bills/" + b + "/whatsapp")));
        JsonNode msg = panel.path("messages").get(0);
        assertThat(msg.path("status").asString()).isEqualTo("READ");
        assertThat(msg.path("deliveredAt").asString()).isNotBlank();
        assertThat(msg.path("readAt").asString()).isNotBlank();

        // Another bill fails on WhatsApp's side: failed with a plain reason, in the bill's history.
        long b2 = bill(firmA, customerA.getId());
        String wamid2 = (String) settled(b2).get("wa_message_id");
        status(firmA, wamid2, "failed", Map.of("errors", List.of(Map.of("code", 131049, "title", "not delivered to maintain healthy ecosystem engagement",
                "error_data", Map.of("details", "In order to maintain a healthy ecosystem engagement, the message failed to be delivered.")))));
        Map<String, Object> f = sends(b2).get(0);
        assertThat(f.get("status")).isEqualTo("FAILED");
        assertThat(f.get("error_code")).isEqualTo(131049);
        assertThat((String) f.get("error_text")).contains("Try again tomorrow");
        assertThat(entries(firmA, "BILL_WHATSAPP_FAILED", b2).get(0).get("actor_name")).isEqualTo("WhatsApp");

        // A status for a message Munim doesn't know, sent just now: left for Meta to send again (503).
        Map<String, Object> value = messagesValue(firmA);
        value.put("statuses", List.of(Map.of("id", "wamid.UNKNOWN" + digits(), "status", "sent",
                "timestamp", String.valueOf(Instant.now().getEpochSecond()), "recipient_id", "91" + mobile)));
        webhook(Map.of("object", "whatsapp_business_account", "entry", List.of(Map.of("id", connection(firmA).get("waba_id"),
                "changes", List.of(Map.of("field", "messages", "value", value))))), 503);
    }

    @Test
    void aCustomersMessage_opensTheWindow_andSendsTheirUnsentBill() throws Exception {
        // A bill saved before the number was connected never went.
        long b = bill(firmA, customerA.getId());
        nothingSent(b);
        connect(firmA, Map.of());
        approveTemplate(firmA);

        // They scan the bill's QR code and send "Send my bills": the 24-hour window opens.
        customerWrites(firmA, "91" + mobile, "Send my bills");
        Map<String, Object> contact = jdbc.queryForMap("SELECT * FROM whatsapp_contacts WHERE phone_number_id = ? AND wa_id = ?",
                connection(firmA).get("phone_number_id"), "91" + mobile);
        assertThat(contact.get("last_inbound_at")).isNotNull();
        // There's nothing to agree to: the customer isn't changed, and nothing is logged on them.
        assertThat(stoppedAt(customerA.getId())).isNull();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM audit_log WHERE entity_type = 'CUSTOMER' AND entity_id = ? AND action LIKE 'CUSTOMER_WHATSAPP%'",
                Integer.class, customerA.getId())).isZero();

        // The bill that never went now goes, in their chat (the window is open).
        Map<String, Object> m = settled(b);
        assertThat(m.get("status")).isEqualTo("SENT");
        assertThat(m.get("kind")).isEqualTo("DOCUMENT");
        assertThat(m.get("trigger_kind")).isEqualTo("REPLY");

        // The same message delivered twice is handled once, and nothing more goes.
        Map<String, Object> value = messagesValue(firmA);
        String id = "wamid.IN" + digits();
        value.put("messages", List.of(Map.of("from", "91" + mobile, "id", id, "timestamp", String.valueOf(Instant.now().getEpochSecond()),
                "type", "text", "text", Map.of("body", "hi"))));
        webhookValue(firmA, value);
        webhookValue(firmA, value);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM whatsapp_events WHERE event_key = ?", Integer.class, "in:" + id)).isEqualTo(1);
        Thread.sleep(700);
        assertThat(sends(b)).hasSize(1);
    }

    @Test
    void stop_stopsTheirBills_untilTheyReplyStart() throws Exception {
        connect(firmA, Map.of());
        approveTemplate(firmA);
        customerWrites(firmA, "91" + mobile, "STOP");
        assertThat(stoppedAt(customerA.getId())).isNotNull();
        List<Map<String, Object>> stops = entries(firmA, "CUSTOMER_WHATSAPP_STOPPED", customerA.getId());
        assertThat(stops).hasSize(1);
        assertThat(stops.get(0).get("actor_role")).isEqualTo("CUSTOMER");
        // One reply says it's done, and how to undo it.
        await("the STOP reply", () -> !stub.texts.isEmpty());
        assertThat(stub.texts.get(0)).startsWith("+91" + mobile).contains(firmA.getName(), "START");

        // A bill saved now doesn't go. Its panel says so (the trader's own WhatsApp is still offered there),
        // and sending by hand from the firm's number is refused.
        long b = bill(firmA, customerA.getId());
        nothingSent(b);
        JsonNode panel = body(call(cashier, firmA, GET("/api/v1/bills/" + b + "/whatsapp")));
        assertThat(panel.path("stopped").asBoolean()).isTrue();
        assertThat(panel.path("canSend").asBoolean()).isFalse();
        assertThat(panel.path("cannotSend").asString()).contains("replied STOP", "START");
        MvcResult refused = call(owner, firmA, post("/api/v1/bills/" + b + "/whatsapp/deliver"));
        assertStatus(refused, 400);
        assertThat(body(refused).path("error").asString()).contains("replied STOP");
        assertThat(sends(b)).isEmpty();

        // Saving the customer's form doesn't undo it (there's no switch), nor does another message.
        Map<String, Object> form = new HashMap<>();
        form.put("name", customerA.getName());
        form.put("phone", mobile);
        assertStatus(call(owner, firmA, put("/api/v1/customers/" + customerA.getId()), form), 200);
        customerWrites(firmA, "91" + mobile, "ok thanks");
        assertThat(stoppedAt(customerA.getId())).isNotNull();
        nothingSent(b);

        // START does: the bill they missed goes, and new ones go again.
        customerWrites(firmA, "91" + mobile, "START");
        assertThat(stoppedAt(customerA.getId())).isNull();
        assertThat(entries(firmA, "CUSTOMER_WHATSAPP_RESUMED", customerA.getId())).hasSize(1);
        Map<String, Object> missed = settled(b);
        assertThat(missed.get("status")).isEqualTo("SENT");
        assertThat(missed.get("trigger_kind")).isEqualTo("REPLY");
        assertThat(settled(bill(firmA, customerA.getId())).get("status")).isEqualTo("SENT");

        // The template's Stop button stops them again; "Send my bills" (the bill's QR code) starts them again.
        tapsStop(firmA);
        assertThat(stoppedAt(customerA.getId())).isNotNull();
        long b3 = bill(firmA, customerA.getId());
        nothingSent(b3);
        customerWrites(firmA, "91" + mobile, "Send my bills");
        assertThat(stoppedAt(customerA.getId())).isNull();
        assertThat(settled(b3).get("status")).isEqualTo("SENT");

        // The customer's history shows each step, in the customer's own name.
        JsonNode history = body(call(owner, firmA, GET("/api/v1/customers/" + customerA.getId() + "/history")));
        assertThat(history.toString()).contains("stopped bills on WhatsApp", "started bills on WhatsApp again", "Sharma ji on WhatsApp");
    }

    // ───────────────────────────────────────────── firms, roles, test mode ──

    @Test
    void onlyTheOwner_connects_andWhoeverSeesBills_sends() throws Exception {
        // Settings → WhatsApp is the Owner's: a Cashier, and a Manager, are refused.
        assertStatus(call(cashier, firmA, GET("/api/v1/whatsapp")), 403);
        assertStatus(call(cashier, firmA, post("/api/v1/whatsapp/connect"), Map.of("code", "c")), 403);
        assertStatus(call(cashier, firmA, post("/api/v1/whatsapp/connect-test")), 403);
        assertStatus(call(mixed, firmB, GET("/api/v1/whatsapp")), 403);
        assertStatus(call(mixed, firmB, delete("/api/v1/whatsapp/connection")), 403);

        connect(firmA, Map.of());
        approveTemplate(firmA);
        assertStatus(call(owner, firmA, put("/api/v1/whatsapp/settings"), Map.of("autoSend", false)), 200);
        long b = bill(firmA, customerA.getId());
        // The bill's Send on WhatsApp: whoever can see bills (as its share button), the Cashier too.
        JsonNode panel = body(call(cashier, firmA, GET("/api/v1/bills/" + b + "/whatsapp")));
        assertThat(panel.path("canSend").asBoolean()).isTrue();
        JsonNode sent = body(call(cashier, firmA, post("/api/v1/bills/" + b + "/whatsapp/deliver")));
        assertThat(sent.path("messages").get(0).path("status").asString()).isEqualTo("SENT");
        assertThat(sent.path("messages").get(0).path("by").asString()).isEqualTo(cashier.getName());
        Map<String, Object> entry = entries(firmA, "BILL_WHATSAPP_SENT", b).get(0);
        assertThat(entry.get("actor_name")).isEqualTo(cashier.getName());
        assertThat(entry.get("actor_role")).isEqualTo("CASHIER");
    }

    /** S-M1: only those who make or change bills send them from the firm's number, and not without limit. */
    @Test
    void onlyThoseWhoMakeOrChangeBillsSend_andSendingByHandIsCapped() throws Exception {
        connect(firmA, Map.of());
        approveTemplate(firmA);
        assertStatus(call(owner, firmA, put("/api/v1/whatsapp/settings"), Map.of("autoSend", false)), 200);
        long b = bill(firmA, customerA.getId());
        // Someone who only sees bills sees the bill's WhatsApp, but can't make the firm send it. No role
        // is like that since the Viewer went (31 Oct 2026): the Inventory Manager's account is given
        // BILLS_VIEW alone by hand.
        User stock = user("stock", FirmRole.INVENTORY_MANAGER.toRole(), owner);
        member(firmA, stock, FirmRole.INVENTORY_MANAGER);
        assertStatus(mvc.perform(get("/api/v1/bills/" + b + "/whatsapp").with(authentication(billsViewOnly(stock)))).andReturn(), 200);
        assertStatus(mvc.perform(post("/api/v1/bills/" + b + "/whatsapp/deliver").with(authentication(billsViewOnly(stock))))
                .andReturn(), 403);
        assertThat(sends(b)).isEmpty();
        // An Accountant (who changes bills) can.
        User accountant = user("accountant", FirmRole.ACCOUNTANT.toRole(), owner);
        member(firmA, accountant, FirmRole.ACCOUNTANT);
        assertStatus(call(accountant, firmA, post("/api/v1/bills/" + b + "/whatsapp/deliver")), 200);

        // At most 5 times a bill in 24 hours (4 more here)...
        for (int i = 0; i < 4; i++) assertStatus(call(owner, firmA, post("/api/v1/bills/" + b + "/whatsapp/deliver")), 200);
        MvcResult capped = call(owner, firmA, post("/api/v1/bills/" + b + "/whatsapp/deliver"));
        assertStatus(capped, 409);
        assertThat(body(capped).path("error").asString()).contains("5 times");
        assertThat(sends(b)).hasSize(5);
        // ...and 300 a firm: other bills are refused once the firm's day is full.
        jdbc.update("""
                INSERT INTO whatsapp_messages (shop_id, bill_id, customer_id, auto, trigger_kind, status, attempts, created_at, updated_at)
                SELECT ?, ?, ?, false, 'MANUAL', 'FAILED', 1, now(), now() FROM generate_series(1, 295)
                """, firmA.getId(), b, customerA.getId());
        long other = bill(firmA, customerA.getId());
        MvcResult firmFull = call(owner, firmA, post("/api/v1/bills/" + other + "/whatsapp/deliver"));
        assertStatus(firmFull, 409);
        assertThat(body(firmFull).path("error").asString()).contains("300 bills");
        // A send that's waiting to be tried again counts too: no second one meanwhile.
        jdbc.update("DELETE FROM whatsapp_messages WHERE bill_id = ?", b);
        jdbc.update("""
                INSERT INTO whatsapp_messages (shop_id, bill_id, customer_id, auto, trigger_kind, status, attempts, next_attempt_at, created_at, updated_at)
                VALUES (?, ?, ?, false, 'MANUAL', 'QUEUED', 1, now() + interval '10 minutes', now(), now())
                """, firmA.getId(), other, customerA.getId());
        assertStatus(call(owner, firmA, post("/api/v1/bills/" + other + "/whatsapp/deliver")), 409);
    }

    // ───────────────────────────────────────────── Meta's outages and answers ──

    /** B-H1: an answer without Meta's code (an HTML 503) is tried again, and never pauses the firm or asks to reconnect. */
    @Test
    void aMetaOutage_isTriedAgain_andNeverPausesTheFirm() throws Exception {
        connect(firmA, Map.of());
        approveTemplate(firmA);
        stub.fail("upload", WhatsAppException.NO_ANSWER);
        long b = bill(firmA, customerA.getId());
        await("the retry to be queued", () -> sends(b).stream().anyMatch(x -> x.get("next_attempt_at") != null));
        assertThat((String) sends(b).get(0).get("error_text")).contains("didn't answer");
        Map<String, Object> c = connection(firmA);
        assertThat(c.get("status")).isEqualTo("CONNECTED");
        assertThat(c.get("paused_until")).isNull();
        assertThat(c.get("problem")).isNull();
        // Tried again: it goes once Meta answers.
        jdbc.update("UPDATE whatsapp_messages SET next_attempt_at = now() - interval '1 second' WHERE bill_id = ?", b);
        sender.sendDue();
        assertThat(settled(b).get("status")).isEqualTo("SENT");
        assertThat(connection(firmA).get("paused_until")).isNull();

        // A failed status without Meta's code: failed in plain words, nothing paused.
        long b2 = bill(firmA, customerA.getId());
        String wamid = (String) settled(b2).get("wa_message_id");
        status(firmA, wamid, "failed", Map.of("errors", List.of(Map.of("title", "Service unavailable"))));
        Map<String, Object> f = sends(b2).get(0);
        assertThat(f.get("status")).isEqualTo("FAILED");
        assertThat(f.get("error_code")).isNull();
        assertThat((String) f.get("error_text")).contains("couldn't deliver");
        c = connection(firmA);
        assertThat(c.get("status")).isEqualTo("CONNECTED");
        assertThat(c.get("paused_until")).isNull();
        // A real revoked token (190) still asks to reconnect: marked just after the failed send is saved,
        // so it's waited for (a slower machine looked in between: CI, 22 Nov 2026), as at line 589.
        stub.fail("upload", 190);
        settled(bill(firmA, customerA.getId()));
        await("the connection to need reconnecting", () -> "NEEDS_RECONNECT".equals(connection(firmA).get("status")));
    }

    /**
     * B-M6: Meta took the message but its answer was lost. It's never sent again on its own: its
     * status webhook names it (biz_opaque_callback_data) and settles it; without one it fails after
     * 10 minutes with "check the customer's chat".
     */
    @Test
    void aLostAnswer_isNeverSentTwice() throws Exception {
        connect(firmA, Map.of());
        approveTemplate(firmA);
        stub.loseAnswer.add("template");
        long b = bill(firmA, customerA.getId());
        await("the send", () -> stub.sent.size() == 1);
        await("the lost answer to be noted", () -> Integer.valueOf(WhatsAppException.NO_ANSWER).equals(sends(b).get(0).get("error_code")));
        Map<String, Object> m = sends(b).get(0);
        assertThat(m.get("status")).isEqualTo("SENDING");
        assertThat(m.get("wa_message_id")).isNull();
        assertThat(stub.lastSent().reference()).isEqualTo("munim-message:" + m.get("id"));
        // Nothing sends it again: not the queue, not "Send my bills", not a press of Send again.
        sender.sendDue();
        customerWrites(firmA, "91" + mobile, "Send my bills");
        assertStatus(call(owner, firmA, post("/api/v1/bills/" + b + "/whatsapp/deliver")), 409);
        Thread.sleep(700);
        assertThat(stub.sent).hasSize(1);
        assertThat(connection(firmA).get("paused_until")).isNull();
        // Its status names it: it's linked, and moves on.
        String wamid = stub.lastSent().messageId();
        status(firmA, wamid, "sent", Map.of("biz_opaque_callback_data", stub.lastSent().reference()));
        status(firmA, wamid, "delivered", Map.of("biz_opaque_callback_data", stub.lastSent().reference()));
        m = sends(b).get(0);
        assertThat(m.get("wa_message_id")).isEqualTo(wamid);
        assertThat(m.get("status")).isEqualTo("DELIVERED");
        assertThat(stub.sent).hasSize(1);

        // No status ever comes: after 10 minutes it fails, asking to check the chat (still sent once).
        // (The customer has written meanwhile, so this one goes in their chat.)
        stub.loseAnswer.add("document");
        long b2 = bill(firmA, customerA.getId());
        await("the second lost answer", () -> !sends(b2).isEmpty() && Integer.valueOf(WhatsAppException.NO_ANSWER).equals(sends(b2).get(0).get("error_code")));
        jdbc.update("UPDATE whatsapp_messages SET updated_at = now() - interval '11 minutes' WHERE bill_id = ?", b2);
        sender.sendDue();
        Map<String, Object> failed = sends(b2).get(0);
        assertThat(failed.get("status")).isEqualTo("FAILED");
        assertThat((String) failed.get("error_text")).contains("Check the customer's chat");
        assertThat(stub.sent).hasSize(2);
        // A late status still finds it: it did go.
        status(firmA, stub.lastSent().messageId(), "delivered", Map.of("biz_opaque_callback_data", stub.lastSent().reference()));
        assertThat(sends(b2).get(0).get("status")).isEqualTo("DELIVERED");
    }

    // ───────────────────────────────────────────────────── STOP and START ──

    /** B-M2: "Don't send my bills" stops them (it never starts them), as does "please stop"; only a whole START starts them. */
    @Test
    void dontSendMyBills_andPleaseStop_stopBills() throws Exception {
        connect(firmA, Map.of());
        approveTemplate(firmA);
        customerWrites(firmA, "91" + mobile, "Don't send my bills");
        assertThat(stoppedAt(customerA.getId())).isNotNull();
        nothingSent(bill(firmA, customerA.getId()));
        customerWrites(firmA, "91" + mobile, "START");
        assertThat(stoppedAt(customerA.getId())).isNull();
        customerWrites(firmA, "91" + mobile, "Please stop");
        assertThat(stoppedAt(customerA.getId())).isNotNull();
        // Ordinary words don't start them again.
        customerWrites(firmA, "91" + mobile, "send my bills and 2 bags of rice");
        assertThat(stoppedAt(customerA.getId())).isNotNull();
    }

    /** B-M3: a STOP is kept on the number, so a customer added (or given that number) later gets nothing until START. */
    @Test
    void aStop_coversCustomersAddedLater_untilStart() throws Exception {
        connect(firmA, Map.of());
        approveTemplate(firmA);
        String later = "9" + (100000000 + ThreadLocalRandom.current().nextInt(899999999));
        // Nobody in the firm has this number yet.
        customerWrites(firmA, "91" + later, "STOP");
        await("the STOP reply", () -> !stub.texts.isEmpty());
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM whatsapp_opt_outs WHERE shop_id = ? AND wa_number = ?", Integer.class,
                firmA.getId(), "91" + later)).isEqualTo(1);

        long added = newCustomer(firmA, "Added later").getId();
        jdbc.update("UPDATE customers SET phone = ? WHERE id = ?", "+91 " + later, added);
        long b = bill(firmA, added);
        nothingSent(b);
        JsonNode panel = body(call(owner, firmA, GET("/api/v1/bills/" + b + "/whatsapp")));
        assertThat(panel.path("stopped").asBoolean()).isTrue();
        assertThat(panel.path("canSend").asBoolean()).isFalse();
        assertStatus(call(owner, firmA, post("/api/v1/bills/" + b + "/whatsapp/deliver")), 400);
        // Another firm isn't affected.
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM whatsapp_opt_outs WHERE shop_id = ?", Integer.class, firmB.getId())).isZero();

        // START from the number: the bill they missed goes, and new ones go.
        customerWrites(firmA, "91" + later, "START");
        assertThat(settled(b).get("status")).isEqualTo("SENT");
        assertThat(settled(bill(firmA, added)).get("status")).isEqualTo("SENT");
    }

    // ────────────────────────────────────────────── connecting, more checks ──

    /** S-L32: the number the browser names must be in the WhatsApp account, as the firm's own token reads it. */
    @Test
    void aNumberNotInTheAccount_isRefused() throws Exception {
        String waba = digits();
        signedUp(waba, digits());
        MvcResult r = call(owner, firmA, post("/api/v1/whatsapp/connect"), Map.of("code", "c-" + digits(), "wabaId", waba, "phoneNumberId", digits()));
        assertStatus(r, 400);
        assertThat(body(r).path("error").asString()).contains("isn't in the WhatsApp account");
        assertThat(jdbc.queryForList("SELECT 1 FROM whatsapp_connections WHERE shop_id = ? AND status = 'CONNECTED'", firmA.getId())).isEmpty();
        assertThat(stub.registered).isEmpty();
    }

    /** B-M8: reconnecting a number registers it with the PIN it had, never a new or empty one. */
    @Test
    void reconnecting_keepsTheNumbersPin() throws Exception {
        String waba = digits(), phone = digits();
        connect(firmA, Map.of("wabaId", waba, "phoneNumberId", phone, "pin", "246810"));
        jdbc.update("UPDATE whatsapp_connections SET status = 'NEEDS_RECONNECT' WHERE shop_id = ?", firmA.getId());
        connect(firmA, Map.of("wabaId", waba, "phoneNumberId", phone));
        assertThat(stub.registered).extracting(StubWhatsAppGateway.RegisterCall::pin).containsExactly("246810", "246810");
        assertThat(settings.decrypt((String) connection(firmA).get("pin_enc"))).isEqualTo("246810");
    }

    /** S-M19: firms on one WhatsApp account share its webhooks: the first to leave doesn't stop them for the other. */
    @Test
    void disconnectingOneFirm_keepsTheSharedAccountsWebhooks() throws Exception {
        String waba = digits();
        connect(firmA, Map.of("wabaId", waba));
        connect(firmB, Map.of("wabaId", waba));
        assertStatus(call(owner, firmA, delete("/api/v1/whatsapp/connection")), 200);
        assertThat(stub.unsubscribed).isEmpty();
        assertStatus(call(owner, firmB, delete("/api/v1/whatsapp/connection")), 200);
        assertThat(stub.unsubscribed).containsExactly(waba);
    }

    /** B-M7: a FLAGGED template can still be sent; REINSTATED is approved again; a PAUSED one can't. */
    @Test
    void aFlaggedTemplate_stillSends() throws Exception {
        connect(firmA, Map.of());
        approveTemplate(firmA);
        templateEvent(firmA, "FLAGGED");
        assertThat(connection(firmA).get("template_status")).isEqualTo("FLAGGED");
        assertThat(settled(bill(firmA, customerA.getId())).get("status")).isEqualTo("SENT");
        templateEvent(firmA, "PAUSED");
        assertThat((String) settled(bill(firmA, customerA.getId())).get("error_text")).contains("paused the bill template");
        templateEvent(firmA, "REINSTATED");
        assertThat(connection(firmA).get("template_status")).isEqualTo("APPROVED");
        templateEvent(firmA, "LOCKED");
        assertThat(connection(firmA).get("template_status")).isEqualTo("APPROVED");
    }

    /** B-L19: a PDF that fails later because the 24-hour window had closed (131047) goes again with the template. */
    @Test
    void aLate131047_sendsTheTemplate() throws Exception {
        connect(firmA, Map.of());
        approveTemplate(firmA);
        customerWrites(firmA, "91" + mobile, "Hello");
        long b = bill(firmA, customerA.getId());
        Map<String, Object> doc = settled(b);
        assertThat(doc.get("kind")).isEqualTo("DOCUMENT");
        status(firmA, (String) doc.get("wa_message_id"), "failed", Map.of("errors", List.of(Map.of("code", 131047, "title", "Re-engagement message"))));
        await("the template", () -> sends(b).size() == 2 && "SENT".equals(sends(b).get(1).get("status")));
        assertThat(sends(b).get(1).get("kind")).isEqualTo("TEMPLATE");
        assertThat(stub.lastSent().kind()).isEqualTo("template");
    }

    /** Meta's template review event for the firm's bill template. */
    private void templateEvent(Shop firm, String event) throws Exception {
        Map<String, Object> c = connection(firm);
        webhook(Map.of("object", "whatsapp_business_account", "entry", List.of(Map.of("id", c.get("waba_id"), "time", Instant.now().toEpochMilli(),
                "changes", List.of(Map.of("field", "message_template_status_update", "value", Map.of(
                        "event", event, "message_template_id", c.get("template_id"),
                        "message_template_name", "munim_bill_v1", "message_template_language", "en", "reason", "NONE")))))), 200);
    }

    @Test
    void anotherFirmsBill_is404() throws Exception {
        connect(firmA, Map.of());
        MvcResult p = call(otherOwner, firmC, post("/api/v1/products"), Map.of("name", "Salt " + run, "sellingPrice", 20, "stockQuantity", 10));
        assertStatus(p, 201);
        long product = body(p).path("id").asLong();
        Map<String, Object> req = new HashMap<>();
        req.put("customerId", newCustomer(firmC, "Their customer").getId());
        req.put("items", List.of(Map.of("productId", product, "quantity", 1)));
        req.put("paidAmount", 0);
        MvcResult made = call(otherOwner, firmC, post("/api/v1/bills"), req);
        assertStatus(made, 201);
        long theirs = body(made).path("id").asLong();
        assertStatus(call(owner, firmA, GET("/api/v1/bills/" + theirs + "/whatsapp")), 404);
        assertStatus(call(owner, firmA, post("/api/v1/bills/" + theirs + "/whatsapp/deliver")), 404);
    }

    @Test
    void everyChange_isInTheActivityLog() throws Exception {
        connect(firmA, Map.of());
        Map<String, Object> connected = entries(firmA, "WHATSAPP_CONNECTED", firmA.getId()).get(0);
        assertThat(connected.get("actor_name")).isEqualTo(owner.getName());
        assertThat((String) connected.get("details")).contains("+91 98111 22233", "Stub Traders");
        approveTemplate(firmA);
        assertThat((String) entries(firmA, "WHATSAPP_STATUS_CHANGED", firmA.getId()).get(0).get("details")).contains("Bill template", "Approved");

        // Sent automatically: by "Munim (automatic)", in the bill's history.
        long b = bill(firmA, customerA.getId());
        settled(b);
        Map<String, Object> sent = entries(firmA, "BILL_WHATSAPP_SENT", b).get(0);
        assertThat(sent.get("actor_name")).isEqualTo(WhatsAppSender.AUTO_ACTOR);
        assertThat((String) sent.get("details")).contains("+91 " + mobile.substring(0, 5), "with the bill template");
        List<String> steps = new ArrayList<>();
        for (JsonNode h : body(call(owner, firmA, GET("/api/v1/bills/" + b))).path("history")) steps.add(h.path("action").asString());
        assertThat(steps).contains("BILL_CREATED", "BILL_WHATSAPP_SENT");

        // The number disconnected.
        assertStatus(call(owner, firmA, delete("/api/v1/whatsapp/connection")), 200);
        assertThat(entries(firmA, "WHATSAPP_DISCONNECTED", firmA.getId())).hasSize(1);

        // Entries from before the opt-in was removed still read right, on the customer too.
        jdbc.update("INSERT INTO audit_log (shop_id, actor_name, actor_role, area, action, entity_type, entity_id, details, changes, performed_at)"
                + " VALUES (?, 'Sharma ji on WhatsApp', 'CUSTOMER', 'CUSTOMERS', 'CUSTOMER_WHATSAPP_OPTED_IN', 'CUSTOMER', ?, 'messaged', ?, now())",
                firmA.getId(), customerA.getId(), "[{\"field\":\"Bills on WhatsApp\",\"from\":\"Off\",\"to\":\"On (messaged the firm)\"}]");
        jdbc.update("INSERT INTO audit_log (shop_id, actor_name, actor_role, area, action, entity_type, entity_id, details, changes, performed_at)"
                + " VALUES (?, ?, 'OWNER', 'CUSTOMERS', 'CUSTOMER_EDITED', 'CUSTOMER', ?, 'edited', ?, now())",
                firmA.getId(), owner.getName(), customerA.getId(), "[{\"field\":\"Bills on WhatsApp\",\"from\":null,\"to\":\"On (agreed on paper)\"}]");
        JsonNode history = body(call(owner, firmA, GET("/api/v1/customers/" + customerA.getId() + "/history")));
        assertThat(history.toString()).contains("agreed to get bills on WhatsApp", "On (messaged the firm)", "On (agreed on paper)");
    }
}
