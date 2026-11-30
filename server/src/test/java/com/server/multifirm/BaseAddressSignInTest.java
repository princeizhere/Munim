package com.server.multifirm;

import tools.jackson.databind.JsonNode;
import com.server.model.Shop;
import com.server.model.User;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

/**
 * Everyone signs in on the base address ({@code munim.test/login}), as in production: one cookie
 * for the base domain ({@code app.cookie.domain}) that every address takes, so nothing is handed
 * over. A firm's address, the app's ({@code app.}) and {@code www.} refuse a sign-in and say
 * where it is; the session then works on a firm's address, the app's and (for the platform admin)
 * the admin console's, and signing out anywhere ends it everywhere.
 */
@TestPropertySource(properties = "app.cookie.domain=munim.test")
class BaseAddressSignInTest extends MultiFirmTestBase {

    private static final String BASE = "munim.test";
    private static final String APP = "app." + BASE;
    private static final String ADMIN = "admin." + BASE;

    /** This test's visitor address: sign-ins are limited per address, and tests shouldn't share one. */
    private final String ip = "10.79." + ThreadLocalRandom.current().nextInt(1, 250) + "."
            + ThreadLocalRandom.current().nextInt(1, 250);

    private static String hostOf(Shop firm) {
        return firm.getSubdomain() + "." + BASE;
    }

    private static int status(MvcResult r) {
        return r.getResponse().getStatus();
    }

    private MvcResult login(String host, String email, String password, String visitor) throws Exception {
        return mvc.perform(post("/api/v1/auth/login").header("Host", host).contentType(MediaType.APPLICATION_JSON)
                .with(r -> { r.setRemoteAddr(visitor); return r; })
                .content(json.writeValueAsString(Map.of("email", email, "password", password)))).andReturn();
    }

    private MvcResult login(String host, User u) throws Exception {
        return login(host, u.getEmail(), "secret123", ip);
    }

    /** The shared session cookie a sign-in on the base address set (the first jwt cookie: see JwtCookies#write). */
    private static String sharedToken(MvcResult r) {
        List<String> jwt = r.getResponse().getHeaders("Set-Cookie").stream().filter(h -> h.startsWith("jwt=")).toList();
        assertThat(jwt).hasSize(2);
        assertThat(jwt.get(0)).contains("Domain=" + BASE).contains("HttpOnly").contains("SameSite=Lax");
        // Any host-only cookie left from before is cleared.
        assertThat(jwt.get(1)).startsWith("jwt=;").contains("Max-Age=0").doesNotContain("Domain=");
        return jwt.get(0).substring("jwt=".length(), jwt.get(0).indexOf(';'));
    }

    private MvcResult on(String host, String token, MockHttpServletRequestBuilder req) throws Exception {
        return mvc.perform(req.header("Host", host).cookie(new Cookie("jwt", token))).andReturn();
    }

    @Test
    void signingInOnTheBaseAddress_setsOneCookieThatEveryAddressTakes() throws Exception {
        MvcResult res = login(BASE, owner);
        assertThat(status(res)).as(res.getResponse().getContentAsString()).isEqualTo(200);
        String token = sharedToken(res);
        // No firm is open on the base address, so none is remembered.
        assertThat(users.findById(owner.getId()).orElseThrow().getLastShopId()).isNull();

        // The base address knows who is signed in, and that the sign-in is shared.
        JsonNode session = body(on(BASE, token, get("/api/v1/auth/session")));
        assertThat(session.path("host").path("kind").asString()).isEqualTo("APEX");
        assertThat(session.path("host").path("sharedSignIn").asBoolean()).isTrue();
        assertThat(session.path("me").path("id").asLong()).isEqualTo(owner.getId());

        // The firm's address: its own data, picked by the host.
        MvcResult customers = on(hostOf(firmA), token, get("/api/v1/customers"));
        assertThat(status(customers)).as(customers.getResponse().getContentAsString()).isEqualTo(200);
        assertThat(customers.getResponse().getHeader("X-Shop-Id-Used")).isEqualTo(String.valueOf(firmA.getId()));
        // The app's address: the firm chooser and Staff.
        assertThat(status(on(APP, token, get("/api/v1/people")))).isEqualTo(200);
        // Opening the firm remembers it, so the next sign-in on the base address offers it first.
        on(hostOf(firmA), token, get("/api/v1/auth/me"));
        assertThat(body(login(BASE, owner)).path("lastShopId").asLong()).isEqualTo(firmA.getId());
    }

    @Test
    void theOtherAddresses_sendSignInToTheBaseAddress() throws Exception {
        for (String host : List.of(APP, hostOf(firmA), "www." + BASE, "nobody-" + run + "." + BASE)) {
            MvcResult res = login(host, owner);
            assertThat(status(res)).as(host).isEqualTo(403);
            assertThat(body(res).path("code").asString()).isEqualTo("SIGN_IN_ON_BASE");
            assertThat(body(res).path("error").asString()).isEqualTo("Sign in at " + BASE + "/login");
            assertThat(res.getResponse().getHeaders("Set-Cookie")).as(host).isEmpty();
        }
        // With the shared cookie, no address needs a hand-over.
        String token = sharedToken(login(BASE, owner));
        for (String target : List.of(APP, hostOf(firmA), ADMIN)) {
            MvcResult r = mvc.perform(post("/api/v1/auth/handoff").header("Host", BASE).cookie(new Cookie("jwt", token))
                    .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(Map.of("target", target))))
                    .andReturn();
            assertThat(status(r)).as(target).isEqualTo(404);
        }
    }

    @Test
    void signingOutOnAFirmsAddress_endsTheSessionEverywhere() throws Exception {
        String token = sharedToken(login(BASE, owner));
        assertThat(status(on(hostOf(firmA), token, get("/api/v1/auth/me")))).isEqualTo(200);

        MvcResult out = on(hostOf(firmA), token, post("/api/v1/auth/logout"));
        assertThat(status(out)).isEqualTo(200);
        // The shared cookie is cleared (and any host-only one).
        assertThat(out.getResponse().getHeaders("Set-Cookie").get(0)).startsWith("jwt=;").contains("Domain=" + BASE);

        for (String host : List.of(BASE, APP, hostOf(firmA))) {
            assertThat(status(on(host, token, get("/api/v1/auth/me")))).as(host).isEqualTo(401);
        }
    }

    @Test
    void signingIn_isRateLimitedPerVisitor_onTheBaseAddressToo() throws Exception {
        String visitor = "10.80." + ThreadLocalRandom.current().nextInt(1, 250) + "."
                + ThreadLocalRandom.current().nextInt(1, 250);
        // Unknown emails: every attempt counts, and no account is locked by them.
        for (int i = 0; i < 30; i++) {
            MvcResult r = login(BASE, "nobody-" + i + "-" + run + "@test.local", "wrong", visitor);
            assertThat(status(r)).as("attempt %d", i + 1).isEqualTo(400);
        }
        MvcResult over = login(BASE, owner.getEmail(), "secret123", visitor);
        assertThat(status(over)).isEqualTo(429);
        assertThat(over.getResponse().getHeaders("Set-Cookie")).isEmpty();
        // Another visitor still signs in.
        assertThat(status(login(BASE, owner))).isEqualTo(200);
    }
}
