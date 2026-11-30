package com.server.multifirm;

import com.server.model.User;
import com.server.security.KnownDevices;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Date;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

/**
 * Sign-in and password limits (security review 30 Oct 2026):
 * <ul>
 *   <li>S-M8: wrong passwords lock out only the visitor who sent them; the account-wide limit
 *       never shuts out a browser the account has signed in on before;</li>
 *   <li>S-L7: every spelling of the email counts against the same account;</li>
 *   <li>S-M5: every address in one IPv6 /64 is one visitor;</li>
 *   <li>S-M9: guessing the current password through a session is limited too;</li>
 *   <li>B-L3: signed out (no session, or an expired or ended one) is 401; signed in without
 *       the permission is still 403.</li>
 * </ul>
 * Each visitor is an address of its own (a fresh IPv6 /64), as the limits are kept between tests.
 */
class AuthLimitsTest extends MultiFirmTestBase {

    @Value("${app.jwt.secret}")
    private String secret;

    /** A /64 no other test uses; an address in it is this plus its last part. */
    private static String network() {
        ThreadLocalRandom r = ThreadLocalRandom.current();
        return "2001:db8:" + Integer.toHexString(r.nextInt(0x10000)) + ":" + Integer.toHexString(r.nextInt(0x10000)) + "::";
    }

    private MvcResult login(String email, String password, String ip, Cookie... cookies) throws Exception {
        MockHttpServletRequestBuilder req = post("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("email", email, "password", password)))
                .with(r -> {
                    r.setRemoteAddr(ip);
                    return r;
                });
        if (cookies.length > 0) req.cookie(cookies);
        return mvc.perform(req).andReturn();
    }

    private static int status(MvcResult r) {
        return r.getResponse().getStatus();
    }

    /** The known-device cookie a sign-in set. */
    private static Cookie deviceCookie(MvcResult r) {
        for (String h : r.getResponse().getHeaders(HttpHeaders.SET_COOKIE)) {
            if (h.startsWith(KnownDevices.COOKIE + "=")) {
                return new Cookie(KnownDevices.COOKIE, h.substring(KnownDevices.COOKIE.length() + 1, h.indexOf(';')));
            }
        }
        throw new AssertionError("no " + KnownDevices.COOKIE + " cookie");
    }

    // ───────────────────────────────────────────────────────── S-M8, S-L7 ──

    @Test
    void wrongPasswordsLockOutOnlyTheVisitorWhoSentThem() throws Exception {
        String attacker = network() + "1";
        for (int i = 0; i < 5; i++) {
            assertThat(status(login(owner.getEmail(), "wrong-" + i, attacker))).as("wrong password %d", i).isEqualTo(400);
        }
        MvcResult locked = login(owner.getEmail(), "secret123", attacker);
        assertThat(status(locked)).isEqualTo(429);
        assertThat(body(locked).path("error").asString()).contains("15 minutes");

        // The owner, somewhere else, signs in.
        assertThat(status(login(owner.getEmail(), "secret123", network() + "1"))).isEqualTo(200);
    }

    @Test
    void everySpellingOfTheEmailCountsAgainstTheSameAccount() throws Exception {
        String attacker = network() + "1";
        String shouting = owner.getEmail().toUpperCase();
        for (int i = 0; i < 5; i++) {
            String email = i % 2 == 0 ? owner.getEmail() : " " + shouting;
            assertThat(status(login(email.trim(), "wrong-" + i, attacker))).isEqualTo(400);
        }
        assertThat(status(login(shouting, "secret123", attacker))).isEqualTo(429);
    }

    @Test
    void manyVisitorsUseUpTheAccountsLimit_butTheOwnersOwnBrowserStillSignsIn() throws Exception {
        Cookie device = deviceCookie(login(owner.getEmail(), "secret123", network() + "1"));

        // Twenty wrong passwords from five places: four each, so no one place is locked.
        for (int place = 0; place < 5; place++) {
            String ip = network() + "1";
            for (int i = 0; i < 4; i++) assertThat(status(login(owner.getEmail(), "wrong-" + i, ip))).isEqualTo(400);
        }

        // A browser the account hasn't signed in on: refused, even with the right password.
        MvcResult stranger = login(owner.getEmail(), "secret123", network() + "1");
        assertThat(status(stranger)).isEqualTo(429);
        assertThat(body(stranger).path("error").asString()).contains("device you've used before");
        // A made-up mark doesn't pass for the owner's browser.
        Cookie forged = new Cookie(KnownDevices.COOKIE, owner.getId() + ".AAAAAAAAAAAAAAAAAAAAAA");
        assertThat(status(login(owner.getEmail(), "secret123", network() + "1", forged))).isEqualTo(429);
        // Another account's mark neither.
        Cookie others = deviceCookie(login(otherOwner.getEmail(), "secret123", network() + "1"));
        assertThat(status(login(owner.getEmail(), "secret123", network() + "1", others))).isEqualTo(429);

        // The owner's own browser, on a new network: signed in.
        assertThat(status(login(owner.getEmail(), "secret123", network() + "1", device))).isEqualTo(200);
    }

    // ──────────────────────────────────────────────────────────────── S-M5 ──

    @Test
    void everyAddressInOneIpv6Slash64_isOneVisitor() throws Exception {
        String net = network();
        for (int i = 0; i < 5; i++) {
            // A new address for every guess, all in the same /64.
            assertThat(status(login(owner.getEmail(), "wrong-" + i, net + Integer.toHexString(i + 1)))).isEqualTo(400);
        }
        assertThat(status(login(owner.getEmail(), "secret123", net + "ffff"))).isEqualTo(429);
    }

    // ──────────────────────────────────────────────────────────────── S-M9 ──

    @Test
    void guessingTheCurrentPasswordThroughASession_isLimited() throws Exception {
        for (int i = 0; i < 5; i++) {
            MvcResult wrong = call(cashier, null, post("/api/v1/auth/change-password"),
                    Map.of("currentPassword", "wrong-" + i, "newPassword", "brandnew789"));
            assertThat(status(wrong)).isEqualTo(400);
        }
        // Locked: even the right one is refused, and so is changing the email with it.
        assertThat(status(call(cashier, null, post("/api/v1/auth/change-password"),
                Map.of("currentPassword", "secret123", "newPassword", "brandnew789")))).isEqualTo(429);
        assertThat(status(call(cashier, null, put("/api/v1/auth/profile"),
                Map.of("name", cashier.getName(), "email", "new-" + cashier.getEmail(), "currentPassword", "secret123"))))
                .isEqualTo(429);
        assertThat(passwordEncoder.matches("secret123",
                jdbc.queryForObject("SELECT password_hash FROM users WHERE id = ?", String.class, cashier.getId()))).isTrue();
    }

    @Test
    void aNewEmailOrPhone_needsTheCurrentPassword() throws Exception {
        String newEmail = "moved-" + run + "@test.local";
        MvcResult none = call(mixed, null, put("/api/v1/auth/profile"), Map.of("name", mixed.getName(), "email", newEmail));
        assertThat(status(none)).isEqualTo(400);
        assertThat(body(none).path("error").asString()).contains("current password");
        assertThat(status(call(mixed, null, put("/api/v1/auth/profile"),
                Map.of("name", mixed.getName(), "email", mixed.getEmail(), "phone", "9876501234", "currentPassword", "nope-123"))))
                .isEqualTo(400);
        // The name alone needs nothing; the email with the right password saves.
        assertThat(status(call(mixed, null, put("/api/v1/auth/profile"),
                Map.of("name", "Renamed " + run, "email", mixed.getEmail())))).isEqualTo(200);
        assertThat(status(call(mixed, null, put("/api/v1/auth/profile"),
                Map.of("name", "Renamed " + run, "email", newEmail, "currentPassword", "secret123")))).isEqualTo(200);
        assertThat(users.findById(mixed.getId()).orElseThrow().getEmail()).isEqualTo(newEmail);
    }

    // ──────────────────────────────────────────────────────────────── B-L3 ──

    private String expiredToken(User u) {
        Instant now = Instant.now();
        return Jwts.builder().subject(String.valueOf(u.getId()))
                .claim("email", u.getEmail()).claim("role", u.getRole().name())
                .claim("sid", "expired-" + UUID.randomUUID())
                .issuedAt(Date.from(now.minus(Duration.ofHours(2)))).expiration(Date.from(now.minus(Duration.ofHours(1))))
                .signWith(Keys.hmacShaKeyFor(Base64.getDecoder().decode(secret))).compact();
    }

    @Test
    void signedOut_is401_signedInWithoutThePermission_is403() throws Exception {
        // No session at all, on a firm route and an account route.
        assertThat(status(mvc.perform(get("/api/v1/customers").header("X-Shop-Id", firmA.getId())).andReturn()))
                .isEqualTo(401);
        assertThat(status(mvc.perform(get("/api/v1/people")).andReturn())).isEqualTo(401);
        // An expired session.
        assertThat(status(mvc.perform(get("/api/v1/customers").header("X-Shop-Id", firmA.getId())
                .cookie(new Cookie("jwt", expiredToken(owner)))).andReturn())).isEqualTo(401);

        // A session ended by signing out.
        MvcResult in = login(cashier.getEmail(), "secret123", network() + "1");
        assertThat(status(in)).isEqualTo(200);
        Cookie jwt = in.getResponse().getCookie("jwt");
        assertThat(status(mvc.perform(get("/api/v1/customers").header("X-Shop-Id", firmA.getId()).cookie(jwt)).andReturn()))
                .isEqualTo(200);
        assertThat(status(mvc.perform(post("/api/v1/auth/logout").cookie(jwt)).andReturn())).isEqualTo(200);
        assertThat(status(mvc.perform(get("/api/v1/customers").header("X-Shop-Id", firmA.getId()).cookie(jwt)).andReturn()))
                .isEqualTo(401);

        // Signed in, but not allowed: still 403.
        assertThat(status(call(cashier, firmA, get("/api/v1/suppliers")))).isEqualTo(403);
        assertThat(status(call(cashier, null, get("/api/v1/people")))).isEqualTo(403);
    }
}
