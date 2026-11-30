package com.server.multifirm;

import tools.jackson.databind.JsonNode;
import com.server.model.Shop;
import com.server.model.User;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MvcResult;

import java.util.HashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

/**
 * The firm's bill terms (1 Nov 2026), set with its other details in Settings ({@code PUT /api/v1/shop}):
 * the bill PDF prints them at its foot. Trimmed, empty means none, at most 500 characters. Settings are
 * the Owner's alone: a Manager or Cashier is refused and nothing changes. Bills carry no UPI ID or pay
 * QR code (owner, 21 Nov 2026): one sent by an older page is ignored.
 */
class FirmBillDetailsTest extends VerifyFixtures {

    private MvcResult save(User u, Shop firm, String billTerms) throws Exception {
        Map<String, Object> req = new HashMap<>();
        req.put("name", firm.getName());
        req.put("billTerms", billTerms);
        return call(u, firm, put("/api/v1/shop"), req);
    }

    private String stored(Shop firm, String column) {
        return jdbc.queryForObject("SELECT " + column + " FROM shops WHERE id = ?", String.class, firm.getId());
    }

    @Test
    void theOwner_setsThem_trimmed_theProfileAndEveryBillCarryThem_andEmptyClearsThem() throws Exception {
        MvcResult r = save(owner, firmA, "  Goods once sold will not be taken back.\nE.&O.E.  ");
        assertStatus(r, 200);
        JsonNode firm = body(r).path("selectedFirm");
        assertThat(firm.path("billTerms").asString()).isEqualTo("Goods once sold will not be taken back.\nE.&O.E.");
        JsonNode me = body(call(owner, firmA, GET("/api/v1/auth/me"))).path("selectedFirm");
        assertThat(me.path("billTerms").asString()).isEqualTo("Goods once sold will not be taken back.\nE.&O.E.");

        // Every bill of the firm carries them for printing, and its PDF prints them.
        long atta = product(firmA, "Atta", 100, 10, null);
        JsonNode bill = dueBill(firmA, customerA.getId(), atta, 1);
        assertThat(bill.path("billTerms").asString()).isEqualTo("Goods once sold will not be taken back.\nE.&O.E.");
        MvcResult pdf = call(owner, firmA, GET("/api/v1/bills/" + bill.path("id").asLong() + "/pdf"));
        assertStatus(pdf, 200);
        try (PDDocument doc = Loader.loadPDF(pdf.getResponse().getContentAsByteArray())) {
            assertThat(new PDFTextStripper().getText(doc).replaceAll("\\s+", " "))
                    .contains("Goods once sold will not be taken back. · E.&O.E.");
        }

        // Empty (or only spaces): none.
        assertStatus(save(owner, firmA, "   "), 200);
        assertThat(stored(firmA, "bill_terms")).isNull();
    }

    @Test
    void termsTooLong_areRefused_andNothingChanges() throws Exception {
        assertStatus(save(owner, firmA, "x".repeat(500)), 200);
        assertThat(stored(firmA, "bill_terms")).hasSize(500);
        assertStatus(save(owner, firmA, "y".repeat(501)), 400);
        assertThat(stored(firmA, "bill_terms")).isEqualTo("x".repeat(500));
    }

    @Test
    void onlyTheOwner_changesThem_aManagerOrCashierIsRefused() throws Exception {
        assertStatus(save(owner, firmB, "Terms of B"), 200);
        // M is a Manager in firm B; S a Cashier in firm A.
        assertStatus(save(mixed, firmB, "The Manager's terms"), 403);
        assertStatus(save(cashier, firmA, "The Cashier's terms"), 403);
        assertThat(stored(firmB, "bill_terms")).isEqualTo("Terms of B");
        assertThat(stored(firmA, "bill_terms")).isNull();
    }

    @Test
    void aUpiIdFromAnOlderPage_isIgnored_andNoBillCarriesOne() throws Exception {
        Map<String, Object> req = new HashMap<>();
        req.put("name", firmA.getName());
        req.put("upiId", "giriraj@okhdfcbank");
        req.put("billTerms", "Thank you");
        MvcResult r = call(owner, firmA, put("/api/v1/shop"), req);
        assertStatus(r, 200);
        assertThat(body(r).path("selectedFirm").has("upiId")).isFalse();

        long atta = product(firmA, "Atta", 100, 10, null);
        JsonNode bill = dueBill(firmA, customerA.getId(), atta, 1);
        assertThat(bill.has("upiId")).isFalse();
        MvcResult pdf = call(owner, firmA, GET("/api/v1/bills/" + bill.path("id").asLong() + "/pdf"));
        assertStatus(pdf, 200);
        try (PDDocument doc = Loader.loadPDF(pdf.getResponse().getContentAsByteArray())) {
            assertThat(new PDFTextStripper().getText(doc)).doesNotContain("Scan to pay", "giriraj@okhdfcbank", "UPI app");
        }
    }
}
