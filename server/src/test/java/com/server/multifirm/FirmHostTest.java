package com.server.multifirm;

import tools.jackson.databind.JsonNode;
import com.server.model.Shop;
import com.server.model.User;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import jakarta.servlet.Filter;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.web.filter.ForwardedHeaderFilter;

import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

/**
 * Each firm at its own web address (base domain {@code munim.test}, from the test
 * properties): the host picks the firm, sign-in and the profile follow it, the admin
 * API stays on its own host, and {@code /public/host} tells the app where it is.
 * Requests to localhost, as in every other test, keep the one-host behaviour.
 */
class FirmHostTest extends MultiFirmTestBase {

    private static final String BASE = "munim.test";

    @Value("${app.jwt.secret}") private String jwtSecret;
    @Autowired private WebApplicationContext context;
    @Autowired @Qualifier("springSecurityFilterChain") private Filter securityFilters;

    private static String hostOf(Shop firm) {
        return firm.getSubdomain() + "." + BASE;
    }

    private String nobody() {
        return "nobody-" + run + "." + BASE;
    }

    /** {@code req} on {@code host}, signed in as {@code u}, with {@code firm} in X-Shop-Id (null = none). */
    private MvcResult on(String host, User u, Shop firm, MockHttpServletRequestBuilder req) throws Exception {
        return mvc.perform(as(u, firm, req).header("Host", host)).andReturn();
    }

    private MvcResult on(String host, User u, Shop firm, MockHttpServletRequestBuilder req, Object body) throws Exception {
        return mvc.perform(as(u, firm, req).header("Host", host).content(json.writeValueAsString(body))).andReturn();
    }

    /** This test's visitor address: sign-ins are limited per address, and tests shouldn't share one. */
    private final String ip = randomIp(78);

    private MvcResult login(String host, User u) throws Exception {
        return mvc.perform(post("/api/v1/auth/login").header("Host", host).contentType(MediaType.APPLICATION_JSON)
                .with(r -> { r.setRemoteAddr(ip); return r; })
                .content(json.writeValueAsString(Map.of("email", u.getEmail(), "password", "secret123")))).andReturn();
    }

    private JsonNode hostInfo(String host) throws Exception {
        MvcResult r = mvc.perform(get("/api/v1/public/host").header("Host", host)).andReturn();
        assertThat(r.getResponse().getStatus()).as(host).isEqualTo(200);
        assertThat(r.getResponse().getHeader("Cache-Control")).isEqualTo("no-store");
        return body(r);
    }

    private static int status(MvcResult r) {
        return r.getResponse().getStatus();
    }

    /** The session cookies a reply sets (a sign-in also sets the known-device cookie). */
    private static List<String> sessionCookies(MvcResult r) {
        return r.getResponse().getHeaders("Set-Cookie").stream().filter(h -> h.startsWith("jwt=")).toList();
    }

    private JsonNode refusal(MvcResult r, int status, String code) throws Exception {
        assertThat(status(r)).as(r.getResponse().getContentAsString()).isEqualTo(status);
        JsonNode b = body(r);
        assertThat(b.path("code").asString()).isEqualTo(code);
        return b;
    }

    private static List<String> fieldNames(JsonNode n) {
        List<String> names = new ArrayList<>();
        n.propertyNames().forEach(names::add);
        return names;
    }

    private static boolean absent(JsonNode n) {
        return n.isNull() || n.isMissingNode();
    }

    /** A session token for {@code u} issued at {@code issuedAt} (the provider always uses "now"). */
    private String tokenIssuedAt(User u, Instant issuedAt) {
        return Jwts.builder().subject(String.valueOf(u.getId()))
                .claim("email", u.getEmail()).claim("role", u.getRole().name())
                .issuedAt(Date.from(issuedAt)).expiration(Date.from(issuedAt.plus(Duration.ofHours(2))))
                .signWith(Keys.hmacShaKeyFor(Base64.getDecoder().decode(jwtSecret)))
                .compact();
    }

    // ───────────────────────────────────────────────────── Firm routes ──

    @Test
    void onAFirmsAddress_theHostPicksTheFirm() throws Exception {
        MvcResult res = on(hostOf(firmA), owner, null, get("/api/v1/customers"));
        assertThat(status(res)).as(res.getResponse().getContentAsString()).isEqualTo(200);
        assertThat(res.getResponse().getHeader("X-Shop-Id-Used")).isEqualTo(String.valueOf(firmA.getId()));
        assertThat(res.getResponse().getContentAsString()).contains("Cust A " + run).doesNotContain("Cust B " + run);

        // Any case, with a port: the same address.
        res = on(hostOf(firmB).toUpperCase() + ":5173", owner, null, get("/api/v1/customers"));
        assertThat(status(res)).isEqualTo(200);
        assertThat(res.getResponse().getHeader("X-Shop-Id-Used")).isEqualTo(String.valueOf(firmB.getId()));
        // The address's own firm in the header is fine.
        res = on(hostOf(firmA), owner, firmA, get("/api/v1/customers"));
        assertThat(status(res)).isEqualTo(200);
        assertThat(res.getResponse().getHeader("X-Shop-Id-Used")).isEqualTo(String.valueOf(firmA.getId()));
    }

    @Test
    void aHeaderForAnotherFirm_isRefused_neverSwapped() throws Exception {
        JsonNode b = refusal(on(hostOf(firmA), owner, firmB, get("/api/v1/customers")), 409, "FIRM_HOST_MISMATCH");
        assertThat(b.path("error").asString()).isEqualTo("This page belongs to another firm. Reload to continue.");
        // A header that isn't an id is just as wrong.
        refusal(mvc.perform(as(owner, null, get("/api/v1/customers")).header("Host", hostOf(firmA))
                .header("X-Shop-Id", "abc")).andReturn(), 409, "FIRM_HOST_MISMATCH");
        // A write with B's id on A's address changes nothing anywhere.
        refusal(on(hostOf(firmA), owner, firmB, put("/api/v1/customers/" + customerB.getId()), Map.of("name", "Moved")),
                409, "FIRM_HOST_MISMATCH");
        assertThat(customers.findById(customerB.getId()).orElseThrow().getName()).isEqualTo("Cust B " + run);
    }

    @Test
    void noFirmAtTheAddress_firmRoutesAreNotFound_accountRoutesStillWork() throws Exception {
        for (String host : List.of(nobody(), "support." + BASE, "deep." + hostOf(firmA))) {
            JsonNode b = refusal(on(host, owner, null, get("/api/v1/customers")), 404, "FIRM_NOT_FOUND");
            assertThat(b.path("error").asString()).isEqualTo("No firm at this address");
        }
        // A header can't stand in for the address.
        refusal(on(nobody(), owner, firmA, get("/api/v1/customers")), 404, "FIRM_NOT_FOUND");

        MvcResult me = on(nobody(), owner, null, get("/api/v1/auth/me"));
        assertThat(status(me)).isEqualTo(200);
        assertThat(body(me).path("id").asLong()).isEqualTo(owner.getId());
        assertThat(status(on(nobody(), owner, null, get("/api/v1/people")))).isEqualTo(200);
    }

    @Test
    void appAdminApiMarketingAndForeignHosts_keepTheHeaderLogic() throws Exception {
        for (String host : List.of("app." + BASE, "admin." + BASE, "api." + BASE, "www." + BASE, BASE, "localhost")) {
            // Two open firms and no header: never guessed.
            refusal(on(host, owner, null, get("/api/v1/customers")), 409, "FIRM_REQUIRED");
            MvcResult res = on(host, owner, firmB, get("/api/v1/customers"));
            assertThat(status(res)).as(host).isEqualTo(200);
            assertThat(res.getResponse().getHeader("X-Shop-Id-Used")).isEqualTo(String.valueOf(firmB.getId()));
            // One open firm: used without a header, as before.
            res = on(host, cashier, null, get("/api/v1/customers"));
            assertThat(status(res)).as(host).isEqualTo(200);
            assertThat(res.getResponse().getHeader("X-Shop-Id-Used")).isEqualTo(String.valueOf(firmA.getId()));
        }
    }

    // ───────────────────────────────────────────────── Sign-in and profile ──

    @Test
    void signingIn_answersOnTheBaseAddress_neverOnAFirmsTheAppsOrWww() throws Exception {
        // A firm's address and the app's have no sign-in of their own: they take the base
        // address's (shared cookie or hand-over). www. sends its visitors there too.
        for (String host : List.of(hostOf(firmB), hostOf(firmB).toUpperCase() + ":5173", nobody(), "app." + BASE,
                "APP." + BASE + ":5173", "www." + BASE)) {
            MvcResult res = login(host, owner);
            JsonNode refused = refusal(res, 403, "SIGN_IN_ON_BASE");
            assertThat(refused.path("error").asString()).isEqualTo("Sign in at " + BASE + "/login");
            assertThat(res.getResponse().getHeaders("Set-Cookie")).as(host).isEmpty();
            // A one-time password link signs in too: the same rule.
            MvcResult set = mvc.perform(post("/api/v1/auth/set-password").header("Host", host)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(json.writeValueAsString(Map.of("token", "not-a-token", "password", "secret456")))).andReturn();
            refusal(set, 403, "SIGN_IN_ON_BASE");
            assertThat(set.getResponse().getHeaders("Set-Cookie")).as(host).isEmpty();
        }
        assertThat(users.findById(owner.getId()).orElseThrow().getLastShopId()).isNull();

        // The base address: signed in with one host-only cookie (no shared cookie domain in
        // tests). No firm is open there, so none is remembered; the last one comes back.
        for (String host : List.of(BASE, BASE.toUpperCase() + ":5173")) {
            MvcResult res = login(host, owner);
            assertThat(status(res)).as(res.getResponse().getContentAsString()).isEqualTo(200);
            assertThat(sessionCookies(res)).hasSize(1);
            assertThat(res.getResponse().getHeader("Set-Cookie")).startsWith("jwt=").doesNotContain("Domain=");
            assertThat(absent(body(res).path("lastShopId"))).isTrue();
        }
        assertThat(users.findById(owner.getId()).orElseThrow().getLastShopId()).isNull();
        // A password link on the base address goes on to check the link (this one is unknown).
        MvcResult set = mvc.perform(post("/api/v1/auth/set-password").header("Host", BASE)
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("token", "not-a-token", "password", "secret456")))).andReturn();
        assertThat(status(set)).as(set.getResponse().getContentAsString()).isEqualTo(400);
        assertThat(set.getResponse().getHeaders("Set-Cookie")).isEmpty();

        // The admin console keeps its own sign-in; the API's host and hosts outside the base
        // domain answer as before (one host).
        for (String host : List.of("admin." + BASE, "api." + BASE, "localhost")) {
            MvcResult other = login(host, owner);
            assertThat(status(other)).as(host + ": " + other.getResponse().getContentAsString()).isEqualTo(200);
        }
    }

    @Test
    void profileOnAFirmsAddress_isThatFirms_andTheAppHostRemembersIt() throws Exception {
        JsonNode me = body(on(hostOf(firmB), owner, null, get("/api/v1/auth/me")));
        assertThat(me.path("selectedFirm").path("id").asLong()).isEqualTo(firmB.getId());
        assertThat(me.path("selectionRejected").asBoolean()).isFalse();
        JsonNode selected = me.path("selectedFirm");
        assertThat(selected.path("subdomain").asString()).isEqualTo(firmB.getSubdomain());
        // Every firm in the list (A, B and D: E has its own owner) carries its web address.
        assertThat(me.path("firms")).hasSize(3);
        for (JsonNode f : me.path("firms")) {
            String expected = shops.findById(f.path("id").asLong()).orElseThrow().getSubdomain();
            assertThat(f.path("subdomain").asString()).as("firm %s", f.path("id")).isEqualTo(expected).isNotBlank();
        }
        assertThat(me.path("lastShopId").asLong()).isEqualTo(firmB.getId());

        // The app's own host has no firm of its own: the remembered one comes back.
        JsonNode app = body(on("app." + BASE, owner, null, get("/api/v1/auth/me")));
        assertThat(app.path("lastShopId").asLong()).isEqualTo(firmB.getId());
        assertThat(app.path("selectionRejected").asBoolean()).isFalse();

        // One host, as before: the tab's firm (the header) is remembered the same way.
        JsonNode local = body(on("localhost", owner, firmA, get("/api/v1/auth/me")));
        assertThat(local.path("selectedFirm").path("id").asLong()).isEqualTo(firmA.getId());
        assertThat(local.path("lastShopId").asLong()).isEqualTo(firmA.getId());
        assertThat(users.findById(owner.getId()).orElseThrow().getLastShopId()).isEqualTo(firmA.getId());
    }

    @Test
    void profileOnAnAddressThePersonCantOpen_saysSo() throws Exception {
        // A's cashier on B's address.
        JsonNode me = body(on(hostOf(firmB), cashier, null, get("/api/v1/auth/me")));
        assertThat(me.path("selectionRejected").asBoolean()).isTrue();
        assertThat(me.path("selectedFirm").path("id").asLong()).isEqualTo(firmA.getId());
        assertThat(absent(me.path("lastShopId"))).isTrue();
        // An owner on their own firm that's still waiting for approval.
        JsonNode pending = body(on(hostOf(firmD), owner, null, get("/api/v1/auth/me")));
        assertThat(pending.path("selectionRejected").asBoolean()).isTrue();
        assertThat(pending.path("selectedFirm").path("id").asLong()).isNotEqualTo(firmD.getId());
        assertThat(users.findById(owner.getId()).orElseThrow().getLastShopId()).isNull();
    }

    // ────────────────────────────────────────────────────── /public/host ──

    @Test
    void publicHost_describesEveryKindOfAddress() throws Exception {
        JsonNode a = hostInfo(hostOf(firmA));
        assertThat(fieldNames(a)).containsExactlyInAnyOrder("enabled", "baseDomain", "kind", "subdomain", "firm",
                "sharedSignIn");
        assertThat(a.path("enabled").asBoolean()).isTrue();
        assertThat(a.path("baseDomain").asString()).isEqualTo(BASE);
        assertThat(a.path("kind").asString()).isEqualTo("FIRM");
        assertThat(a.path("subdomain").asString()).isEqualTo(firmA.getSubdomain());
        assertThat(a.path("firm").path("name").asString()).isEqualTo(firmA.getName());
        // Only the public face: never a status, ids or the owner.
        assertThat(fieldNames(a.path("firm"))).containsExactlyInAnyOrder("name", "logoUrl");
        assertThat(a.path("firm").path("logoUrl").isNull()).isTrue();
        assertThat(a.toString()).doesNotContain("status").doesNotContain(owner.getEmail());

        // Suspended: still its name (its pages explain). Waiting for review: nothing public.
        assertThat(hostInfo(hostOf(firmE)).path("firm").path("name").asString()).isEqualTo(firmE.getName());
        JsonNode d = hostInfo(hostOf(firmD));
        assertThat(d.path("kind").asString()).isEqualTo("FIRM");
        assertThat(d.path("subdomain").asString()).isEqualTo(firmD.getSubdomain());
        assertThat(d.path("firm").isNull()).isTrue();

        // The app's own hosts, and names with no firm (unknown, reserved, too deep).
        Map<String, String> kinds = Map.of("app." + BASE, "APP", "admin." + BASE, "ADMIN", "api." + BASE, "API",
                "www." + BASE, "WWW", BASE, "APEX", nobody(), "UNKNOWN", "support." + BASE, "UNKNOWN",
                "deep." + hostOf(firmA), "UNKNOWN", "app." + BASE + ":5173", "APP");
        for (Map.Entry<String, String> e : kinds.entrySet()) {
            JsonNode info = hostInfo(e.getKey());
            assertThat(info.path("kind").asString()).as(e.getKey()).isEqualTo(e.getValue());
            assertThat(info.path("enabled").asBoolean()).isTrue();
            assertThat(info.path("baseDomain").asString()).isEqualTo(BASE);
            assertThat(absent(info.path("subdomain"))).as(e.getKey()).isTrue();
            assertThat(absent(info.path("firm"))).isTrue();
        }

        // Outside the base domain: one host, as before.
        JsonNode local = hostInfo("localhost");
        assertThat(local.path("kind").asString()).isEqualTo("FOREIGN");
        assertThat(local.path("enabled").asBoolean()).isTrue();
        assertThat(absent(local.path("firm"))).isTrue();
    }

    @Test
    void session_answersTheAddressAndWhoIsSignedIn_inOneCall() throws Exception {
        // Signed out: the address, as /public/host answers it, and nobody.
        MvcResult anon = mvc.perform(get("/api/v1/auth/session").header("Host", hostOf(firmA))).andReturn();
        assertThat(status(anon)).isEqualTo(200);
        assertThat(anon.getResponse().getHeader("Cache-Control")).isEqualTo("no-store");
        assertThat(body(anon).path("host")).isEqualTo(hostInfo(hostOf(firmA)));
        assertThat(body(anon).path("me").isNull()).isTrue();

        // Signed in: the same address, and the profile /auth/me answers there.
        MvcResult signedIn = on(hostOf(firmA), owner, null, get("/api/v1/auth/session"));
        assertThat(status(signedIn)).isEqualTo(200);
        assertThat(body(signedIn).path("host")).isEqualTo(hostInfo(hostOf(firmA)));
        assertThat(body(signedIn).path("me")).isEqualTo(body(on(hostOf(firmA), owner, null, get("/api/v1/auth/me"))));
        assertThat(body(signedIn).path("me").path("selectedFirm").path("id").asLong()).isEqualTo(firmA.getId());

        // The firm's address shows its new name at once (its details are cached with the address).
        String renamed = "Renamed " + run;
        assertThat(status(call(owner, firmA, put("/api/v1/shop"), Map.of("name", renamed)))).isEqualTo(200);
        assertThat(hostInfo(hostOf(firmA)).path("firm").path("name").asString()).isEqualTo(renamed);
    }

    private MvcResult firmNamed(String subdomain) throws Exception {
        return mvc.perform(get("/api/v1/public/host/firms/" + subdomain).header("Host", "app." + BASE)).andReturn();
    }

    @Test
    void publicHost_namesAFirmForTheAppsSignInPage() throws Exception {
        MvcResult r = firmNamed(firmA.getSubdomain());
        assertThat(status(r)).as(r.getResponse().getContentAsString()).isEqualTo(200);
        assertThat(r.getResponse().getHeader("Cache-Control")).isEqualTo("no-store");
        JsonNode face = body(r);
        // Only the public face its own address shows: never a status, ids or the owner.
        assertThat(fieldNames(face)).containsExactlyInAnyOrder("name", "logoUrl");
        assertThat(face.path("name").asString()).isEqualTo(firmA.getName());
        assertThat(body(firmNamed(firmE.getSubdomain().toUpperCase())).path("name").asString()).isEqualTo(firmE.getName());

        // Waiting for review, no firm, the app's own names, badly formed: not found.
        for (String name : List.of(firmD.getSubdomain(), "nobody-" + run, "app", "admin", "support", "a.b", "x".repeat(64))) {
            MvcResult none = firmNamed(name);
            assertThat(status(none)).as(name).isEqualTo(404);
            assertThat(none.getResponse().getContentAsString()).doesNotContain(firmD.getName());
        }

        // Nobody can move a firm to another name (the console's Change was removed on 30 Oct 2026):
        // it keeps answering at its own, and the name asked for is nobody's.
        String address = firmA.getSubdomain();
        String asked = "named-a-" + run;
        MvcResult move = call(superAdmin, null, put("/api/v1/admin/merchants/" + firmA.getId() + "/subdomain"), Map.of("subdomain", asked));
        assertThat(status(move)).as(move.getResponse().getContentAsString()).isIn(404, 405);
        assertThat(body(firmNamed(address)).path("name").asString()).isEqualTo(firmA.getName());
        assertThat(status(firmNamed(asked))).isEqualTo(404);
    }

    private static String randomIp(int secondOctet) {
        return "10." + secondOctet + "." + ThreadLocalRandom.current().nextInt(1, 250) + "."
                + ThreadLocalRandom.current().nextInt(1, 250);
    }

    @Test
    void publicHost_isRateLimitedPerVisitor() throws Exception {
        String ip = randomIp(250);
        MockHttpServletRequestBuilder req = get("/api/v1/public/host").header("Host", "app." + BASE)
                .with(r -> { r.setRemoteAddr(ip); return r; });
        for (int i = 0; i < 300; i++) {
            assertThat(status(mvc.perform(req).andReturn())).as("request %d", i + 1).isEqualTo(200);
        }
        MvcResult over = mvc.perform(req).andReturn();
        assertThat(status(over)).isEqualTo(429);
        assertThat(body(over).toString()).isEqualTo("{\"error\":\"Too many requests\"}");
        // Other visitors are unaffected.
        String otherIp = randomIp(251);
        assertThat(status(mvc.perform(get("/api/v1/public/host").header("Host", "app." + BASE)
                .with(r -> { r.setRemoteAddr(otherIp); return r; })).andReturn())).isEqualTo(200);
    }

    // ────────────────────────────────────────────────────────── Sessions ──

    @Test
    void twoSessionCookies_theNewestValidOneSignsIn() throws Exception {
        // A stale or planted cookie first, then a good one: signed in.
        MvcResult res = mvc.perform(get("/api/v1/auth/me").cookie(new Cookie("jwt", "not-a-token"), cookie(cashier))).andReturn();
        assertThat(status(res)).isEqualTo(200);
        assertThat(body(res).path("id").asLong()).isEqualTo(cashier.getId());

        // Two good ones for different people: the newer sign-in wins, in either order.
        Cookie older = new Cookie("jwt", tokenIssuedAt(cashier, Instant.now().minus(Duration.ofMinutes(30))));
        Cookie newer = new Cookie("jwt", tokenIssuedAt(owner, Instant.now().minus(Duration.ofMinutes(1))));
        for (Cookie[] pair : List.of(new Cookie[]{older, newer}, new Cookie[]{newer, older})) {
            res = mvc.perform(get("/api/v1/auth/me").cookie(pair)).andReturn();
            assertThat(status(res)).isEqualTo(200);
            assertThat(body(res).path("id").asLong()).isEqualTo(owner.getId());
        }
        // The same on a firm route: the owner (of B) works in B, which the cashier couldn't.
        res = mvc.perform(get("/api/v1/customers").header("Host", hostOf(firmB)).cookie(older, newer)).andReturn();
        assertThat(status(res)).isEqualTo(200);

        // No valid cookie: the Authorization header still works; nothing valid at all: signed out.
        res = mvc.perform(get("/api/v1/auth/me").cookie(new Cookie("jwt", "not-a-token"))
                .header("Authorization", "Bearer " + cookie(cashier).getValue())).andReturn();
        assertThat(body(res).path("id").asLong()).isEqualTo(cashier.getId());
        res = mvc.perform(get("/api/v1/auth/me").cookie(new Cookie("jwt", "x"), new Cookie("jwt", "y"))).andReturn();
        assertThat(status(res)).isEqualTo(401);
    }

    @Test
    void signingInOnLocalhost_setsOneHostOnlyCookie_asBefore() throws Exception {
        MvcResult res = login("localhost", owner);
        assertThat(status(res)).isEqualTo(200);
        assertThat(sessionCookies(res)).hasSize(1);
        assertThat(res.getResponse().getHeader("Set-Cookie")).startsWith("jwt=").doesNotContain("Domain=");
        // Two open firms, no address and no header: the default firm, nothing remembered.
        assertThat(body(res).path("selectedFirm").path("id").asLong()).isEqualTo(firmA.getId());
        assertThat(absent(body(res).path("lastShopId"))).isTrue();

        MvcResult out = mvc.perform(post("/api/v1/auth/logout")).andReturn();
        assertThat(status(out)).isEqualTo(200);
        assertThat(out.getResponse().getHeaders("Set-Cookie")).hasSize(1);
        assertThat(out.getResponse().getHeader("Set-Cookie")).startsWith("jwt=;").contains("Max-Age=0")
                .doesNotContain("Domain=");
    }

    // ───────────────────────────────────────────────────── Admin console ──

}
