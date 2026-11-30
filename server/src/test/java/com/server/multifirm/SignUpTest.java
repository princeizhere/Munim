package com.server.multifirm;

import com.server.model.User;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * Sign up (no invite, no approval): anyone types their details and their shop's, and the account and
 * its first firm are made at once, running, with a web address from the shop's name; the person is
 * signed in and can bill straight away. An email that has an account is refused (they sign in), and so
 * are a weak password, a bad mobile number and a missing name or shop.
 */
class SignUpTest extends VerifyFixtures {

    private Map<String, Object> details(String email, String shopName) {
        Map<String, Object> m = new HashMap<>();
        m.put("name", "Ramesh Gupta");
        m.put("email", email);
        m.put("phone", "9876543210");
        m.put("password", "Munim-Signup-2026");
        m.put("shopName", shopName);
        m.put("address", "Main Road, Sausar");
        return m;
    }

    private MvcResult signUp(Map<String, Object> body) throws Exception {
        return mvc.perform(post("/api/v1/auth/signup").contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(body))).andReturn();
    }

    private static Cookie sessionOf(MvcResult r) {
        for (Cookie c : r.getResponse().getCookies()) {
            if (c.getMaxAge() != 0 && c.getValue() != null && !c.getValue().isEmpty() && c.getName().toLowerCase().contains("token")) return c;
        }
        // The session cookie's name isn't this test's business: the one cookie with a value.
        for (Cookie c : r.getResponse().getCookies()) {
            if (c.getValue() != null && !c.getValue().isEmpty()) return c;
        }
        throw new AssertionError("no session cookie set");
    }

    private String email() {
        return "signup-" + UUID.randomUUID().toString().substring(0, 8) + "@verify.test";
    }

    @Test
    void anyoneSignsUp_getsAnAccountAndARunningFirm_signedIn_andCanBillAtOnce() throws Exception {
        String email = email();
        String shop = "Gupta Kirana " + run;
        MvcResult r = signUp(details(email.toUpperCase(), shop));
        assertStatus(r, 201);
        JsonNode me = body(r);
        assertThat(me.path("email").asString()).isEqualTo(email);
        assertThat(me.path("isOwner").asBoolean()).isTrue();
        assertThat(me.path("accountPermissions").toString()).contains("STAFF_MANAGE");
        JsonNode firm = me.path("selectedFirm");
        assertThat(firm.path("name").asString()).isEqualTo(shop);
        assertThat(firm.path("subdomain").asString()).isEqualTo(com.server.service.SubdomainRules.fromName(shop));
        assertThat(firm.path("role").asString()).isEqualTo("OWNER");
        long shopId = firm.path("id").asLong();

        // In the database: an owner, and their firm running.
        assertThat(jdbc.queryForObject("SELECT role FROM users WHERE email = ?", String.class, email)).isEqualTo("OWNER");
        assertThat(jdbc.queryForObject("SELECT status FROM shops WHERE id = ?", String.class, shopId)).isEqualTo("ACTIVE");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM warehouses WHERE shop_id = ? AND is_default", Long.class, shopId))
                .isEqualTo(1L);

        // Signed in: the cookie opens the profile, and a product and a bill are made with it.
        Cookie session = sessionOf(r);
        JsonNode again = body(mvc.perform(get("/api/v1/auth/me").cookie(session)).andReturn());
        assertThat(again.path("selectedFirm").path("id").asLong()).isEqualTo(shopId);
        MvcResult product = mvc.perform(post("/api/v1/products").cookie(session).header("X-Shop-Id", shopId)
                .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(Map.of(
                        "name", "Atta 5kg", "sellingPrice", 250, "mrp", 260, "stockQuantity", 10, "unit", "PC"))))
                .andReturn();
        assertStatus(product, 201);
        long productId = body(product).path("id").asLong();
        MvcResult bill = mvc.perform(post("/api/v1/bills").cookie(session).header("X-Shop-Id", shopId)
                .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(Map.of(
                        "items", List.of(Map.of("productId", productId, "quantity", 2)), "paidAmount", 500, "paymentMode", "CASH"))))
                .andReturn();
        assertThat(bill.getResponse().getStatus()).as(bill.getResponse().getContentAsString()).isEqualTo(201);
    }

    @Test
    void anEmailWithAnAccount_isRefused_whateverItsCapitals_andNothingMore_isMade() throws Exception {
        String email = email();
        assertStatus(signUp(details(email, "First Shop " + run)), 201);
        long firms = jdbc.queryForObject("SELECT count(*) FROM shops", Long.class);
        MvcResult again = signUp(details(email.toUpperCase(), "Second Shop " + run));
        assertStatus(again, 409);
        assertThat(body(again).path("error").asString()).isEqualTo("An account with this email already exists. Sign in instead.");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM shops", Long.class)).isEqualTo(firms);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM users WHERE lower(email) = ?", Long.class, email)).isEqualTo(1L);
    }

    @Test
    void wrongDetails_areRefused_andNothingIsMade() throws Exception {
        long users = jdbc.queryForObject("SELECT count(*) FROM users", Long.class);
        Map<String, Object> weak = details(email(), "Weak " + run);
        weak.put("password", "123");
        Map<String, Object> noShop = details(email(), "");
        Map<String, Object> badPhone = details(email(), "Phone " + run);
        badPhone.put("phone", "12345");
        Map<String, Object> badEmail = details("not-an-email", "Email " + run);
        Map<String, Object> noName = details(email(), "Name " + run);
        noName.put("name", " ");
        for (Map<String, Object> body : List.of(weak, noShop, badPhone, badEmail, noName)) {
            assertStatus(signUp(body), 400);
        }
        assertThat(jdbc.queryForObject("SELECT count(*) FROM users", Long.class)).isEqualTo(users);
    }

    @Test
    void twoShopsWithTheSameName_getTheirOwnWebAddresses() throws Exception {
        String shop = "Shree Ganesh Traders " + run;
        String a = body(signUp(details(email(), shop))).path("selectedFirm").path("subdomain").asString();
        String b = body(signUp(details(email(), shop))).path("selectedFirm").path("subdomain").asString();
        assertThat(a).isEqualTo(com.server.service.SubdomainRules.fromName(shop));
        assertThat(b).isEqualTo(a + "-2");
    }

}
