package com.server.multifirm;

import tools.jackson.databind.JsonNode;
import com.server.model.Shop;
import com.server.model.User;
import com.server.security.AccessCache;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketHttpHeaders;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.client.standard.StandardWebSocketClient;
import org.springframework.web.socket.handler.TextWebSocketHandler;

import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

/**
 * Handing a sign-in over from the base address, where everyone signs in, to a firm's (or
 * the app's, or the admin console's), as on {@code *.localhost} where the cookie can't be
 * shared: the test cookie domain is unset, so hand-overs are on. And signing out, which
 * ends the session on every address.
 */
class SignInHandoffTest extends MultiFirmTestBase {

    private static final String BASE = "munim.test";
    /** The base address: everyone signs in here, and it hands the sign-in over. */
    private static final String HOME = BASE;
    private static final String APP = "app." + BASE;
    private static final String EXPIRED = "This sign-in link has expired. Sign in again.";

    @LocalServerPort private int port;
    @Value("${app.jwt.secret}") private String jwtSecret;
    @Autowired private AccessCache accessCache;

    /** This test's visitor address: the redeem limit is per address, and tests shouldn't share one. */
    private final String ip = "10.77." + ThreadLocalRandom.current().nextInt(1, 250) + "."
            + ThreadLocalRandom.current().nextInt(1, 250);

    private static String hostOf(Shop firm) {
        return firm.getSubdomain() + "." + BASE;
    }

    private static int status(MvcResult r) {
        return r.getResponse().getStatus();
    }

    private static MockHttpServletRequestBuilder withToken(MockHttpServletRequestBuilder req, String token) {
        return token == null ? req : req.cookie(new Cookie("jwt", token));
    }

    /** Signs in with the password on {@code host}; the session token from its cookie. */
    private String signIn(String host, User u) throws Exception {
        MvcResult r = mvc.perform(post("/api/v1/auth/login").header("Host", host).contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("email", u.getEmail(), "password", "secret123")))).andReturn();
        assertThat(status(r)).as(r.getResponse().getContentAsString()).isEqualTo(200);
        return r.getResponse().getCookie("jwt").getValue();
    }

    private MvcResult issue(String host, String token, String target) throws Exception {
        return mvc.perform(withToken(post("/api/v1/auth/handoff"), token).header("Host", host)
                .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(Map.of("target", target))))
                .andReturn();
    }

    /** A code issued on the base address for {@code target}. */
    private String code(String token, String target) throws Exception {
        MvcResult r = issue(HOME, token, target);
        assertThat(status(r)).as(target + ": " + r.getResponse().getContentAsString()).isEqualTo(200);
        assertThat(r.getResponse().getHeader("Cache-Control")).isEqualTo("no-store");
        return body(r).path("code").asString();
    }

    private MvcResult redeem(String host, String code) throws Exception {
        return mvc.perform(post("/api/v1/auth/handoff/redeem").header("Host", host)
                .with(r -> { r.setRemoteAddr(ip); return r; })
                .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(Map.of("code", code))))
                .andReturn();
    }

    private void refusedAsExpired(MvcResult r) throws Exception {
        assertThat(status(r)).as(r.getResponse().getContentAsString()).isEqualTo(400);
        assertThat(body(r).path("error").asString()).isEqualTo(EXPIRED);
        assertThat(r.getResponse().getHeaders("Set-Cookie")).isEmpty();
    }

    private MvcResult me(String host, String token) throws Exception {
        return mvc.perform(withToken(get("/api/v1/auth/me"), token).header("Host", host)).andReturn();
    }

    private MvcResult logout(String host, String token) throws Exception {
        return mvc.perform(withToken(post("/api/v1/auth/logout"), token).header("Host", host)).andReturn();
    }

    /** A session token for {@code u} issued at {@code issuedAt}, with no session id. */
    private String tokenIssuedAt(User u, Instant issuedAt) {
        return Jwts.builder().subject(String.valueOf(u.getId()))
                .claim("email", u.getEmail()).claim("role", u.getRole().name())
                .issuedAt(Date.from(issuedAt)).expiration(Date.from(issuedAt.plus(Duration.ofHours(2))))
                .signWith(Keys.hmacShaKeyFor(Base64.getDecoder().decode(jwtSecret)))
                .compact();
    }

    // ────────────────────────────────────────────────────────── Issuing ──

    @Test
    void issuing_needsASignedInPerson() throws Exception {
        assertThat(status(issue(HOME, null, hostOf(firmA)))).isEqualTo(401);
        assertThat(status(issue(HOME, "not-a-token", hostOf(firmA)))).isEqualTo(401);
    }

    @Test
    void issuing_onlyForTheAppsOwnAddresses() throws Exception {
        String token = signIn(HOME, owner);
        // Unknown, reserved, too deep, the API host, outside the base domain, nothing at all; and
        // the base address and www., which never redeem a code.
        for (String target : List.of("nobody-" + run + "." + BASE, "support." + BASE, "deep." + hostOf(firmA),
                "api." + BASE, "localhost", "localhost:5173", "example.com", "10.0.0.7", "",
                "www." + BASE, BASE, BASE.toUpperCase() + ":5173")) {
            MvcResult r = issue(HOME, token, target);
            assertThat(status(r)).as(target).isEqualTo(404);
            assertThat(body(r).path("error").asString()).isEqualTo("Not found");
        }
        // A firm's address, the app's or the admin console's: any person may get a code; the firm's
        // access is checked there.
        for (String target : List.of(hostOf(firmA), hostOf(firmC), APP, "admin." + BASE,
                hostOf(firmB).toUpperCase() + ":5173")) {
            assertThat(code(token, target)).as(target).matches("^[A-Za-z0-9_-]{43}$");
        }
        // Stored as the bare host, and only the code's hash.
        List<String> hosts = jdbc.queryForList("SELECT host FROM sign_in_handoffs WHERE user_id = ?", String.class,
                owner.getId());
        assertThat(hosts).contains(hostOf(firmB), hostOf(firmA), APP, "admin." + BASE).noneMatch(h -> h.contains(":"));
        String code = code(token, hostOf(firmA));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM sign_in_handoffs WHERE code_hash = ?", Long.class, code))
                .isZero();
        assertThat(jdbc.queryForList("SELECT code_hash FROM sign_in_handoffs WHERE user_id = ?", String.class,
                owner.getId())).allMatch(h -> h.matches("^[0-9a-f]{64}$"));
    }

    // ───────────────────────────────────────────────────────── Redeeming ──

    @Test
    void redeemingOnTheRightHost_signsIn_withAHostOnlyCookie_forTheHostsFirm() throws Exception {
        String token = signIn(HOME, owner);
        String code = code(token, hostOf(firmB) + ":5173");

        // Public: no cookie needed. The port doesn't matter.
        MvcResult r = redeem(hostOf(firmB) + ":5173", code);
        assertThat(status(r)).as(r.getResponse().getContentAsString()).isEqualTo(200);
        assertThat(r.getResponse().getHeaders("Set-Cookie")).hasSize(1);
        assertThat(r.getResponse().getHeader("Set-Cookie")).startsWith("jwt=").doesNotContain("Domain=");
        JsonNode me = body(r);
        assertThat(me.path("id").asLong()).isEqualTo(owner.getId());
        assertThat(me.path("selectedFirm").path("id").asLong()).isEqualTo(firmB.getId());
        assertThat(me.path("selectionRejected").asBoolean()).isFalse();
        assertThat(me.path("lastShopId").asLong()).isEqualTo(firmB.getId());
        assertThat(users.findById(owner.getId()).orElseThrow().getLastShopId()).isEqualTo(firmB.getId());

        // The new session works on that firm's address.
        String firmToken = r.getResponse().getCookie("jwt").getValue();
        MvcResult customers = mvc.perform(get("/api/v1/customers").header("Host", hostOf(firmB))
                .cookie(new Cookie("jwt", firmToken))).andReturn();
        assertThat(status(customers)).isEqualTo(200);
        assertThat(customers.getResponse().getHeader("X-Shop-Id-Used")).isEqualTo(String.valueOf(firmB.getId()));
    }

    @Test
    void aCodeForTheAppsAddress_signsInThere_withNoFirmOpen() throws Exception {
        // The firm chooser and My firms live on app.: signed in there from the base address.
        String token = signIn(HOME, owner);
        MvcResult r = redeem(APP + ":5173", code(token, APP));
        assertThat(status(r)).as(r.getResponse().getContentAsString()).isEqualTo(200);
        assertThat(r.getResponse().getHeaders("Set-Cookie")).hasSize(1);
        assertThat(r.getResponse().getHeader("Set-Cookie")).startsWith("jwt=").doesNotContain("Domain=");
        String appToken = r.getResponse().getCookie("jwt").getValue();
        assertThat(tokens.getSid(appToken)).isEqualTo(tokens.getSid(token));
        assertThat(body(r).path("id").asLong()).isEqualTo(owner.getId());
        assertThat(status(me(APP, appToken))).isEqualTo(200);
        assertThat(status(mvc.perform(get("/api/v1/people").header("Host", APP)
                .cookie(new Cookie("jwt", appToken))).andReturn())).isEqualTo(200);
    }

    @Test
    void aCodeForAFirmThePersonCantOpen_signsInWithoutAccess() throws Exception {
        // A's cashier on B's address: signed in, the reply says B was refused, and B's data stays closed.
        String code = code(signIn(HOME, cashier), hostOf(firmB));
        MvcResult r = redeem(hostOf(firmB), code);
        assertThat(status(r)).isEqualTo(200);
        assertThat(body(r).path("selectionRejected").asBoolean()).isTrue();
        String token = r.getResponse().getCookie("jwt").getValue();
        assertThat(status(mvc.perform(get("/api/v1/customers").header("Host", hostOf(firmB))
                .cookie(new Cookie("jwt", token))).andReturn())).isEqualTo(403);
    }

    @Test
    void redeemingOnAnotherHost_isRefused() throws Exception {
        String token = signIn(HOME, owner);
        String code = code(token, hostOf(firmA));
        refusedAsExpired(redeem(hostOf(firmB), code));
        refusedAsExpired(redeem(HOME, code));
        refusedAsExpired(redeem(APP, code));
        refusedAsExpired(redeem("admin." + BASE, code));
    }

    @Test
    void redeemingTwice_isRefusedTheSecondTime() throws Exception {
        String code = code(signIn(HOME, owner), hostOf(firmA));
        assertThat(status(redeem(hostOf(firmA), code))).isEqualTo(200);
        refusedAsExpired(redeem(hostOf(firmA), code));
    }

    @Test
    void anExpiredOrUnknownCode_isRefused() throws Exception {
        String code = code(signIn(HOME, owner), hostOf(firmA));
        jdbc.update("UPDATE sign_in_handoffs SET expires_at = now() - interval '1 second' WHERE user_id = ?",
                owner.getId());
        refusedAsExpired(redeem(hostOf(firmA), code));
        refusedAsExpired(redeem(hostOf(firmA), "not-a-code"));
        refusedAsExpired(redeem(hostOf(firmA), ""));
    }

    @Test
    void redeeming_isRateLimitedPerVisitor() throws Exception {
        for (int i = 0; i < 30; i++) {
            assertThat(status(redeem(hostOf(firmA), "guess-" + i))).as("attempt %d", i + 1).isEqualTo(400);
        }
        MvcResult over = redeem(hostOf(firmA), "guess-30");
        assertThat(status(over)).isEqualTo(429);
        assertThat(body(over).toString()).isEqualTo("{\"error\":\"Too many requests\"}");
        // Other visitors are unaffected.
        MvcResult other = mvc.perform(post("/api/v1/auth/handoff/redeem").header("Host", hostOf(firmA))
                .with(r -> { r.setRemoteAddr("10.78.1.1"); return r; })
                .contentType(MediaType.APPLICATION_JSON).content("{\"code\":\"guess\"}")).andReturn();
        assertThat(status(other)).isEqualTo(400);
    }

    // ──────────────────────────────────────────────────────── Signing out ──

    @Test
    void theHandoverKeepsTheSession_soSigningOutOnOneAddressEndsBoth() throws Exception {
        String appToken = signIn(HOME, owner);
        String sid = tokens.getSid(appToken);
        assertThat(sid).matches("^[0-9a-f]{32}$");

        MvcResult r = redeem(hostOf(firmA), code(appToken, hostOf(firmA)));
        assertThat(status(r)).isEqualTo(200);
        String firmToken = r.getResponse().getCookie("jwt").getValue();
        assertThat(tokens.getSid(firmToken)).isEqualTo(sid);
        // A code issued before signing out...
        String pending = code(appToken, hostOf(firmB));
        assertThat(status(me(HOME, appToken))).isEqualTo(200);
        assertThat(status(me(hostOf(firmA), firmToken))).isEqualTo(200);

        MvcResult out = logout(hostOf(firmA), firmToken);
        assertThat(status(out)).isEqualTo(200);
        assertThat(out.getResponse().getHeader("Set-Cookie")).startsWith("jwt=;").contains("Max-Age=0");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM revoked_sessions WHERE sid = ?", Long.class, sid)).isOne();

        // Both addresses are signed out.
        assertThat(status(me(HOME, appToken))).isEqualTo(401);
        assertThat(status(me(hostOf(firmA), firmToken))).isEqualTo(401);
        assertThat(status(issue(HOME, appToken, hostOf(firmB)))).isEqualTo(401);
        // ...is no use afterwards.
        refusedAsExpired(redeem(hostOf(firmB), pending));
        // Signing out again changes nothing.
        assertThat(status(logout(HOME, appToken))).isEqualTo(200);

        // A new sign-in is a new session.
        String again = signIn(HOME, owner);
        assertThat(tokens.getSid(again)).isNotEqualTo(sid);
        assertThat(status(me(HOME, again))).isEqualTo(200);
    }

    @Test
    void aTokenWithoutASessionId_stillWorks() throws Exception {
        String old = cookie(cashier).getValue();
        assertThat(tokens.getSid(old)).isNull();
        assertThat(status(me(HOME, old))).isEqualTo(200);
        assertThat(status(mvc.perform(get("/api/v1/customers").header("Host", hostOf(firmA))
                .cookie(new Cookie("jwt", old))).andReturn())).isEqualTo(200);

        // No session to hand over (signing out on the firm's address couldn't end this one):
        // refused, and the cookie cleared, so the person signs in again and gets a session.
        MvcResult r = issue(HOME, old, hostOf(firmA));
        assertThat(status(r)).isEqualTo(401);
        assertThat(r.getResponse().getHeader("Set-Cookie")).startsWith("jwt=;").contains("Max-Age=0");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM sign_in_handoffs WHERE user_id = ?", Long.class,
                cashier.getId())).isZero();

        // Nothing to end on sign-out: it runs out on its own, as before.
        assertThat(status(logout(HOME, old))).isEqualTo(200);
        assertThat(status(me(HOME, old))).isEqualTo(200);
    }

    @Test
    void aSignedOutToken_isAnonymousEverywhere() throws Exception {
        String token = signIn(HOME, cashier);
        assertThat(status(logout(HOME, token))).isEqualTo(200);

        // Firm routes, on a firm's address and on one host: answered as with no token at all.
        for (String host : List.of(hostOf(firmA), "localhost")) {
            int anonymous = status(mvc.perform(get("/api/v1/customers").header("Host", host)).andReturn());
            assertThat(anonymous).isIn(401, 403);
            MvcResult r = mvc.perform(get("/api/v1/customers").header("Host", host)
                    .cookie(new Cookie("jwt", token))).andReturn();
            assertThat(status(r)).as(host).isEqualTo(anonymous);
            assertThat(r.getResponse().getHeader("X-Shop-Id-Used")).isEqualTo("none");
            assertThat(r.getResponse().getContentAsString()).doesNotContain("Cust A " + run);
        }
        // As a bearer token too.
        assertThat(status(mvc.perform(get("/api/v1/auth/me").header("Authorization", "Bearer " + token))
                .andReturn())).isEqualTo(401);

        // A signed-out cookie never shadows an older one that still works.
        String older = tokenIssuedAt(owner, Instant.now().minus(Duration.ofMinutes(30)));
        for (Cookie[] pair : List.of(new Cookie[]{new Cookie("jwt", token), new Cookie("jwt", older)},
                new Cookie[]{new Cookie("jwt", older), new Cookie("jwt", token)})) {
            MvcResult r = mvc.perform(get("/api/v1/auth/me").cookie(pair)).andReturn();
            assertThat(status(r)).isEqualTo(200);
            assertThat(body(r).path("id").asLong()).isEqualTo(owner.getId());
        }
    }

    @Test
    void aSignedOutToken_isRefusedByTheVoiceSocket_andALiveOneCloses() throws Exception {
        String ended = signIn(HOME, cashier);
        assertThat(status(logout(HOME, ended))).isEqualTo(200);

        Watcher cookie = new Watcher();
        openVoice("jwt=" + ended, "?shopId=" + firmA.getId(), cookie);
        assertThat(cookie.closed.get(10, TimeUnit.SECONDS).getCode()).isEqualTo(CloseStatus.NOT_ACCEPTABLE.getCode());
        Watcher param = new Watcher();
        openVoice(null, "?shopId=" + firmA.getId() + "&token=" + ended, param);
        assertThat(param.closed.get(10, TimeUnit.SECONDS).getCode()).isEqualTo(CloseStatus.NOT_ACCEPTABLE.getCode());

        // Open while signed in; signing out (on another address) closes it.
        String live = signIn(HOME, cashier);
        Watcher w = new Watcher();
        WebSocketSession s = openVoice("jwt=" + live, "?shopId=" + firmA.getId(), w);
        assertThat(w.firstMessage.get(10, TimeUnit.SECONDS)).contains("error"); // no speech key in tests
        assertThat(s.isOpen()).isTrue();
        assertThat(status(logout(hostOf(firmA), live))).isEqualTo(200);
        CloseStatus closed = w.closed.get(10, TimeUnit.SECONDS);
        assertThat(closed.getCode()).isEqualTo(CloseStatus.POLICY_VIOLATION.getCode());
        assertThat(closed.getReason()).isEqualTo("Signed out");
    }

    // ─────────────────────────────────────────────── Password changes ──

    private MvcResult changePassword(String host, String token, String current, String next) throws Exception {
        return mvc.perform(withToken(post("/api/v1/auth/change-password"), token).header("Host", host)
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("currentPassword", current, "newPassword", next)))).andReturn();
    }

    @Test
    void changingThePassword_endsEveryOtherSession_butKeepsThisOne() throws Exception {
        long until = System.currentTimeMillis() + 10_000; // the voice socket hears of it through the listener
        while (!accessCache.isCaching() && System.currentTimeMillis() < until) Thread.sleep(50);

        String here = signIn(HOME, cashier);
        String elsewhere = signIn(HOME, cashier);
        String pending = code(elsewhere, hostOf(firmA)); // asked for by the other session, not used yet
        Watcher w = new Watcher();
        WebSocketSession socket = openVoice("jwt=" + elsewhere, "?shopId=" + firmA.getId(), w);
        assertThat(w.firstMessage.get(10, TimeUnit.SECONDS)).contains("error"); // no speech key in tests
        assertThat(socket.isOpen()).isTrue();

        assertThat(status(changePassword(APP, here, "wrong-one", "newsecret456"))).isEqualTo(400);
        MvcResult changed = changePassword(APP, here, "secret123", "newsecret456");
        assertThat(status(changed)).as(changed.getResponse().getContentAsString()).isEqualTo(200);
        String renewed = changed.getResponse().getCookie("jwt").getValue();
        assertThat(tokens.getSid(renewed)).isEqualTo(tokens.getSid(here));

        // This device goes on; every token from before the change is signed out, whatever its session.
        assertThat(status(me(HOME, renewed))).isEqualTo(200);
        assertThat(status(me(HOME, here))).isEqualTo(401);
        assertThat(status(me(HOME, elsewhere))).isEqualTo(401);
        assertThat(status(mvc.perform(get("/api/v1/customers").header("Host", hostOf(firmA))
                .cookie(new Cookie("jwt", elsewhere))).andReturn())).isIn(401, 403);
        refusedAsExpired(redeem(hostOf(firmA), pending));
        CloseStatus closed = w.closed.get(10, TimeUnit.SECONDS);
        assertThat(closed.getReason()).isEqualTo("Signed out");
        Watcher again = new Watcher();
        openVoice("jwt=" + elsewhere, "?shopId=" + firmA.getId(), again);
        assertThat(again.closed.get(10, TimeUnit.SECONDS).getCode()).isEqualTo(CloseStatus.NOT_ACCEPTABLE.getCode());

        // Signing in again in the same second as the change counts.
        MvcResult login = mvc.perform(post("/api/v1/auth/login").header("Host", HOME).contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("email", cashier.getEmail(), "password", "newsecret456")))).andReturn();
        assertThat(status(login)).isEqualTo(200);
        assertThat(status(me(HOME, login.getResponse().getCookie("jwt").getValue()))).isEqualTo(200);
        // A hand-over from the renewed session works.
        assertThat(status(redeem(hostOf(firmA), code(renewed, hostOf(firmA))))).isEqualTo(200);
    }

    // ───────────────────────────────────────────────────────── Host info ──

    @Test
    void sharedSignIn_isOff_withoutASharedCookieDomain() throws Exception {
        for (String host : List.of(hostOf(firmA), APP, "admin." + BASE, BASE, "nobody-" + run + "." + BASE, "localhost")) {
            MvcResult r = mvc.perform(get("/api/v1/public/host").header("Host", host)).andReturn();
            assertThat(status(r)).isEqualTo(200);
            JsonNode sharedSignIn = body(r).path("sharedSignIn");
            assertThat(sharedSignIn.isBoolean()).as(host).isTrue();
            assertThat(sharedSignIn.asBoolean()).as(host).isFalse();
        }
    }

    // ──────────────────────────────────────────────────── Access cache ──

    @Test
    void aSignOutAnnouncement_leavesTheAccessCacheAlone() throws Exception {
        // Only meaningful while the cache is in use (the listener is connected).
        long until = System.currentTimeMillis() + 10_000;
        while (!accessCache.isCaching() && System.currentTimeMillis() < until) Thread.sleep(50);
        assertThat(accessCache.isCaching()).isTrue();

        assertThat(accessCache.get(cashier.getId()).active()).isTrue();
        // Turned off behind the cache's back (no announcement): the cached answer stays.
        jdbc.update("UPDATE users SET is_active = false WHERE id = ?", cashier.getId());
        assertThat(accessCache.get(cashier.getId()).active()).isTrue();

        accessCache.handle("x:" + "ab".repeat(16));
        assertThat(accessCache.get(cashier.getId()).active()).isTrue();
        // Any other announcement still clears.
        accessCache.handle("u:" + cashier.getId());
        assertThat(accessCache.get(cashier.getId()).active()).isFalse();
    }

    // ─────────────────────────────────────────────────────── Voice socket ──

    private static class Watcher extends TextWebSocketHandler {
        final CompletableFuture<CloseStatus> closed = new CompletableFuture<>();
        final CompletableFuture<String> firstMessage = new CompletableFuture<>();

        @Override
        protected void handleTextMessage(WebSocketSession session, TextMessage message) {
            firstMessage.complete(message.getPayload());
        }

        @Override
        public void afterConnectionClosed(WebSocketSession session, CloseStatus status) {
            closed.complete(status);
        }
    }

    /** Opens the voice socket on localhost with this Cookie header (null = none) and query. */
    private WebSocketSession openVoice(String cookieHeader, String query, Watcher w) throws Exception {
        WebSocketHttpHeaders headers = new WebSocketHttpHeaders();
        if (cookieHeader != null) headers.add(HttpHeaders.COOKIE, cookieHeader);
        return new StandardWebSocketClient()
                .execute(w, headers, URI.create("ws://localhost:" + port + "/ws/voice" + query))
                .get(10, TimeUnit.SECONDS);
    }
}
