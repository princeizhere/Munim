package com.server.multifirm;

import com.server.controller.TlsAllowedController;
import com.server.model.Shop;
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
 * Firm web addresses behind an edge that terminates HTTPS (Caddy now, CloudFront later), as in
 * production: server.forward-headers-strategy=framework and the visitor's address in X-Real-IP.
 * <ul>
 *   <li>{@code GET /public/tls-allowed?domain=}: the edge's on-demand certificates are only for the
 *       app's own addresses and real firms' (base domain {@code munim.test}, from the test properties).</li>
 *   <li>The page's own calls need no APP_ALLOWED_ORIGINS entry on any address (the README's rule 4),
 *       while a call from another of the app's addresses stays refused (rule 3).</li>
 * </ul>
 */
@TestPropertySource(properties = {
        "server.forward-headers-strategy=framework",
        "app.client-ip-header=X-Real-IP",
})
class TlsAllowedTest extends MultiFirmTestBase {

    private static final String BASE = "munim.test";

    private static String hostOf(Shop firm) {
        return firm.getSubdomain() + "." + BASE;
    }

    private static String randomIp() {
        ThreadLocalRandom r = ThreadLocalRandom.current();
        return "10." + r.nextInt(1, 250) + "." + r.nextInt(1, 250) + "." + r.nextInt(1, 250);
    }

    /** One caller for the whole test, so other tests' calls never count against it. */
    private final String ip = randomIp();

    private MvcResult ask(String domain) throws Exception {
        return ask(domain, ip);
    }

    /** As Caddy asks: straight to the server on 127.0.0.1:8080, nothing forwarded. */
    private MvcResult ask(String domain, String caller) throws Exception {
        MockHttpServletRequestBuilder req = get("/api/v1/public/tls-allowed").header("Host", "127.0.0.1:8080")
                .header("X-Real-IP", caller);
        if (domain != null) req.param("domain", domain);
        return mvc.perform(req).andReturn();
    }

    private void assertAnswer(String domain, int expected) throws Exception {
        MvcResult r = ask(domain);
        assertThat(r.getResponse().getStatus()).as(String.valueOf(domain)).isEqualTo(expected);
        assertThat(r.getResponse().getContentAsString()).as(String.valueOf(domain)).isEmpty();
        assertThat(r.getResponse().getHeader("Cache-Control")).isEqualTo("no-store");
    }

    @Test
    void theAppsOwnAddressesAndEveryFirms_getACertificate() throws Exception {
        assertAnswer(BASE, 200);
        assertAnswer("www." + BASE, 200);
        assertAnswer("app." + BASE, 200);
        assertAnswer("admin." + BASE, 200);
        assertAnswer(hostOf(firmA), 200);
        // A firm still waiting for approval, or suspended, has an address all the same.
        assertAnswer(hostOf(firmD), 200);
        assertAnswer(hostOf(firmE), 200);
        // The same name in capitals, with a trailing dot or a port.
        assertAnswer(hostOf(firmB).toUpperCase(), 200);
        assertAnswer(hostOf(firmB) + ".", 200);
        assertAnswer(hostOf(firmB) + ":443", 200);
    }

    @Test
    void anyOtherName_getsNone() throws Exception {
        assertAnswer("nobody-" + run + "." + BASE, 404);             // no firm there
        assertAnswer("api." + BASE, 404);                             // the app's, but nothing links there
        assertAnswer("staff." + BASE, 404);                           // reserved, never a firm's
        assertAnswer("x." + hostOf(firmA), 404);                      // two labels deep
        assertAnswer("-bad-." + BASE, 404);                           // not a valid name
        assertAnswer("*." + BASE, 404);                               // a wildcard
        assertAnswer("example.com", 404);                             // outside the base domain
        assertAnswer(hostOf(firmA).replace(BASE, "munim.test.example.com"), 404);
        assertAnswer("evil" + BASE, 404);                             // ends like it, but isn't under it
        assertAnswer("15.252.169.38", 404);                           // an IP address
        assertAnswer("a".repeat(250) + "." + BASE, 404);              // longer than a host name can be
        assertAnswer("", 404);
        assertAnswer(null, 404);
    }

    @Test
    void aClosedFirmsAddress_getsNone() throws Exception {
        Shop closed = shop("Closed Firm", owner, Shop.Status.CLOSED);
        assertAnswer(hostOf(closed), 404);
    }

    @Test
    void eachCallerHasABudget() throws Exception {
        String flood = randomIp();
        for (int i = 0; i < TlsAllowedController.MAX_PER_MINUTE; i++) {
            assertThat(ask("nobody-" + i + "-" + run + "." + BASE, flood).getResponse().getStatus()).isEqualTo(404);
        }
        // Over its budget: refused (Caddy gives no certificate), whatever the name.
        assertThat(ask(hostOf(firmA), flood).getResponse().getStatus()).isEqualTo(429);
        // Another caller isn't affected.
        assertThat(ask(hostOf(firmA), randomIp()).getResponse().getStatus()).isEqualTo(200);
    }

    // ───────────────────────────────────────────── the page's own calls behind the edge ──

    /** A sign-in sent by a page on {@code origin} to {@code host}, through the edge (https, the browser's Host). */
    private MvcResult signInFrom(String origin, String host) throws Exception {
        return mvc.perform(post("/api/v1/auth/login")
                .header("Host", host)
                .header("X-Forwarded-Proto", "https")
                .header("X-Forwarded-Host", host)
                .header("X-Forwarded-For", "198.51.100.7")
                .header("X-Real-IP", randomIp())
                .header("Origin", origin)
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("email", owner.getEmail(), "password", "secret123"))))
                .andReturn();
    }

    @Test
    void thePagesOwnCalls_needNoAllowedOrigin() throws Exception {
        // The sign-in page, on the base address.
        MvcResult r = signInFrom("https://" + BASE, BASE);
        assertThat(r.getResponse().getStatus()).as(r.getResponse().getContentAsString()).isEqualTo(200);

        // A firm's page calling its own address's API.
        r = mvc.perform(as(owner, null, get("/api/v1/customers"))
                .header("Host", hostOf(firmA)).header("X-Forwarded-Proto", "https")
                .header("X-Forwarded-Host", hostOf(firmA)).header("X-Real-IP", ip)
                .header("Origin", "https://" + hostOf(firmA))).andReturn();
        assertThat(r.getResponse().getStatus()).as(r.getResponse().getContentAsString()).isEqualTo(200);
        assertThat(r.getResponse().getHeader("X-Shop-Id-Used")).isEqualTo(String.valueOf(firmA.getId()));
    }

    @Test
    void anotherOfTheAppsAddresses_staysRefused() throws Exception {
        // A firm's page, the app's or www.'s can't sign in through the base address's API (a page
        // there could otherwise sign the visitor in to an account of its choosing); nor can a firm's
        // call another firm's with the shared sign-in.
        for (String origin : List.of("https://" + hostOf(firmA), "https://app." + BASE, "https://www." + BASE,
                "http://" + BASE, "https://evil.example")) {
            MvcResult r = signInFrom(origin, BASE);
            assertThat(r.getResponse().getStatus()).as(origin).isEqualTo(403);
            assertThat(r.getResponse().getContentAsString()).as(origin).isEqualTo("Invalid CORS request");
            assertThat(r.getResponse().getHeaders("Set-Cookie")).as(origin).isEmpty();
        }
        MvcResult r;
        r = mvc.perform(as(owner, null, get("/api/v1/customers"))
                .header("Host", hostOf(firmB)).header("X-Forwarded-Proto", "https")
                .header("X-Forwarded-Host", hostOf(firmB)).header("X-Real-IP", ip)
                .header("Origin", "https://" + hostOf(firmA))).andReturn();
        assertThat(r.getResponse().getStatus()).isEqualTo(403);
        assertThat(r.getResponse().getContentAsString()).doesNotContain("Cust B " + run);
    }
}
