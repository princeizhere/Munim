package com.server.multifirm;

import tools.jackson.databind.JsonNode;
import com.server.model.Shop;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MvcResult;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

/**
 * Sharing a bill on WhatsApp (26 Oct 2026): the bill's PDF for the phone's share sheet, and a
 * link the customer opens without signing in. A link opens only its own bill, stops when it
 * expires or the bill goes, and nothing about the firm beyond that bill is shown.
 */
class BillShareTest extends VerifyFixtures {

    private long bill;
    private String billNumber;

    @BeforeEach
    void aBill() throws Exception {
        jdbc.update("UPDATE customers SET phone = ? WHERE id = ?", "+91 98765 43210", customerA.getId());
        long product = product(firmA, "Atta", 400, 20, null);
        JsonNode b = dueBill(firmA, customerA.getId(), product, 2);
        bill = b.path("id").asLong();
        billNumber = b.path("billNumber").asString();
    }

    private JsonNode share(Object body) throws Exception {
        MvcResult r = mvc.perform(as(owner, firmA, post("/api/v1/bills/" + bill + "/whatsapp/send"))
                .header("Origin", "http://localhost")
                .content(json.writeValueAsString(body))).andReturn();
        assertStatus(r, 200);
        return body(r);
    }

    private MvcResult open(String path) throws Exception {
        return mvc.perform(get("/api/v1/public/bills/" + path).with(x -> { x.setRemoteAddr("10.55.0.1"); return x; })).andReturn();
    }

    @Test
    void aLink_opensTheBillForTheCustomer_withoutSignIn() throws Exception {
        JsonNode share = share(Map.of());
        String token = share.path("token").asString();
        assertThat(token).hasSize(43);
        assertThat(share.path("phone").asString()).isEqualTo("919876543210");
        assertThat(share.path("text").asString()).contains(billNumber, firmA.getName(), "Total: Rs. 800.00", "Due: Rs. 800.00");
        String url = share.path("url").asString();
        assertThat(url).startsWith("https://wa.me/919876543210?text=");
        assertThat(URLDecoder.decode(url.substring(url.indexOf("text=") + 5), StandardCharsets.UTF_8))
                .endsWith("View or download: http://localhost/b/" + token);
        // Only the token's hash is kept.
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM bill_share_links WHERE token_hash = ?", Integer.class, token)).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM bill_share_links WHERE bill_id = ?", Integer.class, bill)).isEqualTo(1);

        MvcResult page = open(token);
        assertStatus(page, 200);
        JsonNode b = body(page);
        assertThat(b.path("billNumber").asString()).isEqualTo(billNumber);
        assertThat(b.path("firmName").asString()).isEqualTo(firmA.getName());
        assertThat(b.path("items").get(0).path("quantity").asInt()).isEqualTo(2);
        assertThat(b.path("due").decimalValue()).isEqualByComparingTo("800");
        assertThat(page.getResponse().getContentAsString()).doesNotContain("98765");
        assertThat(page.getResponse().getHeader("X-Robots-Tag")).contains("noindex");
        assertThat(page.getResponse().getHeader("Cache-Control")).contains("no-store");
        assertThat(page.getResponse().getHeader("Referrer-Policy")).isEqualTo("no-referrer");

        MvcResult pdf = open(token + "/pdf");
        assertStatus(pdf, 200);
        assertThat(pdf.getResponse().getContentType()).isEqualTo("application/pdf");
        assertThat(new String(pdf.getResponse().getContentAsByteArray(), 0, 5)).isEqualTo("%PDF-");

        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM audit_log WHERE action = 'BILL_SHARED' AND entity_id = ?",
                Integer.class, bill)).isEqualTo(1);
    }

    @Test
    void sharingThePdf_storesNoLink_butIsNoted() throws Exception {
        JsonNode share = share(Map.of("link", false));
        assertThat(share.path("token").isNull()).isTrue();
        assertThat(share.path("url").asString()).doesNotContain("%2Fb%2F");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM bill_share_links WHERE bill_id = ?", Integer.class, bill)).isZero();
        assertThat(jdbc.queryForObject("SELECT details FROM audit_log WHERE action = 'BILL_SHARED' AND entity_id = ?",
                String.class, bill)).endsWith("as a PDF");
    }

    @Test
    void wrongExpiredOrDeletedLinks_allSayNotFound() throws Exception {
        String token = share(Map.of()).path("token").asString();
        assertThat(open("A".repeat(43)).getResponse().getStatus()).as("unknown").isEqualTo(404);
        assertThat(open("abc").getResponse().getStatus()).as("wrong shape").isEqualTo(404);

        jdbc.update("UPDATE bill_share_links SET expires_at = now() - interval '1 day' WHERE bill_id = ?", bill);
        assertThat(open(token).getResponse().getStatus()).as("expired").isEqualTo(404);
        assertThat(open(token + "/pdf").getResponse().getStatus()).as("expired pdf").isEqualTo(404);

        String fresh = share(Map.of()).path("token").asString();
        assertThat(open(fresh).getResponse().getStatus()).isEqualTo(200);
        assertStatus(call(owner, firmA, delete("/api/v1/bills/" + bill), Map.of("reason", "Made twice")), 204);
        assertThat(open(fresh).getResponse().getStatus()).as("bill deleted").isEqualTo(404);
    }

    @Test
    void aSuspendedFirmsLinks_stopWorking() throws Exception {
        String token = share(Map.of()).path("token").asString();
        shops.findById(firmA.getId()).ifPresent(s -> { s.setStatus(Shop.Status.SUSPENDED); shops.save(s); });
        assertThat(open(token).getResponse().getStatus()).isEqualTo(404);
    }

    @Test
    void staffWhoSeeBills_getThePdf_otherFirmsDont() throws Exception {
        MvcResult asCashier = call(cashier, firmA, GET("/api/v1/bills/" + bill + "/pdf"));
        assertStatus(asCashier, 200);
        assertThat(asCashier.getResponse().getHeader("Content-Disposition")).contains("filename=\"Bill-" + billNumber.replaceAll("[^A-Za-z0-9-]", "-") + ".pdf\"");
        assertThat(call(otherOwner, firmA, GET("/api/v1/bills/" + bill + "/pdf")).getResponse().getStatus()).isEqualTo(403);
        assertThat(call(owner, firmB, GET("/api/v1/bills/" + bill + "/pdf")).getResponse().getStatus()).isEqualTo(404);
        // A cashier can share too.
        MvcResult share = call(cashier, firmA, post("/api/v1/bills/" + bill + "/whatsapp/send"), Map.of());
        assertStatus(share, 200);
    }
}
