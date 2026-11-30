package com.server.multifirm;

import com.server.exception.TwoStepException;
import com.server.model.User;
import com.server.security.Totp;
import com.server.service.TwoStepService;
import com.server.whatsapp.WhatsAppSettings;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.util.AopTestUtils;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tools.jackson.databind.JsonNode;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * Security checklist 31 Oct 2026, item 14 (lock dangerous tools): two-step sign-in for the Munim admin,
 * whose account can make a password link for any owner (TwoStepService).
 * <ul>
 *   <li>Until it's set up nothing changes; set up with the app's first code, it ends the account's
 *       other sessions and answers 10 recovery codes;</li>
 *   <li>then the password alone is refused (TWO_STEP_REQUIRED); the app's code (one step either side,
 *       never one taken before) or a recovery code (once) signs in; wrong codes count against the
 *       sign-in limits;</li>
 *   <li>an owner's password link needs a code from this session in the last 15 minutes
 *       (TWO_STEP_AGAIN), given again in the console;</li>
 *   <li>owners and staff sign in as before, and can't reach any of it.</li>
 * </ul>
 * Each test has its own admin (the shared one stays without it), each sign-in its own address (the
 * limits are kept between tests), and the codes' clock is fixed and moved by the test.
 */
class TwoStepSignInTest extends MultiFirmTestBase {

    @Autowired private TwoStepService twoStepBean;

    private TwoStepService twoStep;
    private Object realKeys;
    private Object realClock;
    private User admin;
    /** The codes' time step now (the fixed clock is 10 s into it). */
    private long step;

    @BeforeEach
    void setUpAdminAndKey() {
        twoStep = AopTestUtils.getUltimateTargetObject(twoStepBean);
        realKeys = ReflectionTestUtils.getField(twoStep, "keys");
        realClock = ReflectionTestUtils.getField(twoStep, "clock");
        // The tests' server has no WHATSAPP_TOKEN_KEY: one for these tests only.
        ReflectionTestUtils.setField(twoStep, "keys", new WhatsAppSettings("", "", "", "", "", "v26.0",
                "https://graph.facebook.com", "dGVzdC1vbmx5LWtleS1mb3ItdHdvLXN0ZXAtdGVzdHM=", "", "", ""));
        step = Totp.step(Instant.now().getEpochSecond());
        at(step);
        admin = user("admin-2fa", User.Role.SUPER_ADMIN, null);
    }

    @AfterEach
    void putBack() {
        ReflectionTestUtils.setField(twoStep, "keys", realKeys);
        ReflectionTestUtils.setField(twoStep, "clock", realClock);
        // Its secret is under this test's key: left in the kept database, every later start would say it can't be read.
        jdbc.update("DELETE FROM two_step_logins WHERE user_id = ?", admin.getId());
    }

    /** The codes' clock, 10 s into time step {@code s}. */
    private void at(long s) {
        ReflectionTestUtils.setField(twoStep, "clock",
                Clock.fixed(Instant.ofEpochSecond(s * Totp.STEP_SECONDS + 10), ZoneOffset.UTC));
    }

    private static String network() {
        ThreadLocalRandom r = ThreadLocalRandom.current();
        return "2001:db8:" + Integer.toHexString(r.nextInt(0x10000)) + ":" + Integer.toHexString(r.nextInt(0x10000)) + "::1";
    }

    private MvcResult login(User u, String code, String ip) throws Exception {
        Map<String, Object> body = new HashMap<>(Map.of("email", u.getEmail(), "password", "secret123"));
        if (code != null) body.put("code", code);
        return mvc.perform(post("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(body))
                .with(r -> {
                    r.setRemoteAddr(ip);
                    return r;
                })).andReturn();
    }

    private MvcResult login(User u, String code) throws Exception {
        return login(u, code, network());
    }

    /** The session cookie a response set. */
    private static Cookie jwt(MvcResult r) {
        for (String h : r.getResponse().getHeaders(HttpHeaders.SET_COOKIE)) {
            if (h.startsWith("jwt=") && !h.startsWith("jwt=;")) return new Cookie("jwt", h.substring(4, h.indexOf(';')));
        }
        throw new AssertionError("no jwt cookie");
    }

    private MvcResult as(Cookie session, MockHttpServletRequestBuilder req, Object body) throws Exception {
        req.cookie(session).contentType(MediaType.APPLICATION_JSON);
        if (body != null) req.content(json.writeValueAsString(body));
        return mvc.perform(req).andReturn();
    }

    private static int status(MvcResult r) {
        return r.getResponse().getStatus();
    }

    /** The secret a setup showed, and the session that set it up (signed in with the password alone). */
    private record SetUp(String secret, Cookie session, List<String> recoveryCodes) {}

    /** Signs the admin in, starts the setup and confirms it with the app's code for this step. */
    private SetUp turnOn() throws Exception {
        MvcResult in = login(admin, null);
        assertThat(status(in)).isEqualTo(200);
        Cookie session = jwt(in);
        MvcResult setup = as(session, post("/api/v1/admin/two-step/setup"), null);
        assertThat(status(setup)).as(setup.getResponse().getContentAsString()).isEqualTo(200);
        String secret = body(setup).path("secret").asString().replace(" ", "");
        MvcResult confirmed = as(session, post("/api/v1/admin/two-step/confirm"), Map.of("code", Totp.code(secret, step)));
        assertThat(status(confirmed)).as(confirmed.getResponse().getContentAsString()).isEqualTo(200);
        List<String> codes = new ArrayList<>();
        body(confirmed).path("recoveryCodes").forEach(c -> codes.add(c.asString()));
        return new SetUp(secret, jwt(confirmed), codes);
    }

    @Test
    void onceOn_thePasswordAloneIsRefused_theRightCodeSignsIn_onceEach_andOtherSessionsEnded() throws Exception {
        Cookie other = jwt(login(admin, null)); // a session from before it was on
        SetUp on = turnOn();
        assertThat(on.recoveryCodes()).hasSize(10).doesNotHaveDuplicates();
        assertThat(jdbc.queryForObject("SELECT recovery_codes FROM two_step_logins WHERE user_id = ?", String.class, admin.getId()))
                .doesNotContain(on.recoveryCodes().get(0));
        // The session from before never gave a code: ended. The one that set it up goes on (its new cookie).
        assertThat(status(as(other, get("/api/v1/admin/two-step"), null))).isEqualTo(401);
        JsonNode status = body(as(on.session(), get("/api/v1/admin/two-step"), null));
        assertThat(status.path("on").asBoolean()).isTrue();
        assertThat(status.path("recoveryCodesLeft").asInt()).isEqualTo(10);

        MvcResult noCode = login(admin, null);
        assertThat(status(noCode)).isEqualTo(400);
        assertThat(body(noCode).path("code").asString()).isEqualTo(TwoStepException.REQUIRED);
        assertThat(noCode.getResponse().getHeaders(HttpHeaders.SET_COOKIE)).noneMatch(h -> h.startsWith("jwt="));

        at(step + 1);
        MvcResult wrong = login(admin, otherThan(on.secret(), step + 1));
        assertThat(status(wrong)).isEqualTo(400);
        assertThat(body(wrong).path("code").asString()).isEqualTo(TwoStepException.REQUIRED);
        assertThat(body(wrong).path("error").asString()).contains("isn't right");

        String code = Totp.code(on.secret(), step + 1);
        assertThat(status(login(admin, code.substring(0, 3) + " " + code.substring(3)))).isEqualTo(200);
        // The same code again, in the same 30 seconds: refused.
        MvcResult replay = login(admin, code);
        assertThat(status(replay)).isEqualTo(400);
        assertThat(body(replay).path("error").asString()).contains("just used");

        // A phone's clock a step behind or ahead is fine; further off isn't.
        at(step + 3);
        assertThat(status(login(admin, Totp.code(on.secret(), step + 2)))).isEqualTo(200);
        assertThat(status(login(admin, Totp.code(on.secret(), step + 4)))).isEqualTo(200);
        at(step + 6);
        assertThat(status(login(admin, Totp.code(on.secret(), step + 9)))).isEqualTo(400);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_log WHERE user_id = ? AND action = 'TWO_STEP_FAILED'",
                Integer.class, admin.getId())).isGreaterThanOrEqualTo(2);
    }

    @Test
    void aRecoveryCode_signsInOnce() throws Exception {
        SetUp on = turnOn();
        String recovery = on.recoveryCodes().get(3);
        assertThat(status(login(admin, recovery.toUpperCase()))).isEqualTo(200);
        MvcResult again = login(admin, recovery);
        assertThat(status(again)).isEqualTo(400);
        assertThat(body(again).path("code").asString()).isEqualTo(TwoStepException.REQUIRED);
        assertThat(body(as(on.session(), get("/api/v1/admin/two-step"), null)).path("recoveryCodesLeft").asInt()).isEqualTo(9);
        // Another one still works.
        assertThat(status(login(admin, on.recoveryCodes().get(4)))).isEqualTo(200);
    }

    @Test
    void wrongCodes_lockTheVisitorOut_asWrongPasswordsDo() throws Exception {
        SetUp on = turnOn();
        at(step + 1);
        String attacker = network();
        for (int i = 0; i < 4; i++) {
            assertThat(status(login(admin, otherThan(on.secret(), step + 1), attacker))).as("wrong code %d", i).isEqualTo(400);
        }
        // The sign-in that asked for the code counted too: five in all, so even the right code is refused now.
        assertThat(status(login(admin, null, attacker))).isEqualTo(400);
        MvcResult locked = login(admin, Totp.code(on.secret(), step + 1), attacker);
        assertThat(status(locked)).isEqualTo(429);
        // The admin, elsewhere, signs in.
        assertThat(status(login(admin, Totp.code(on.secret(), step + 1)))).isEqualTo(200);

        // In the console, too: five wrong codes and the code checks there wait 15 minutes.
        Cookie session = on.session();
        for (int i = 0; i < 5; i++) {
            assertThat(status(as(session, post("/api/v1/admin/two-step/verify"), Map.of("code", otherThan(on.secret(), step + 1)))))
                    .isEqualTo(400);
        }
        at(step + 2);
        assertThat(status(as(session, post("/api/v1/admin/two-step/verify"), Map.of("code", Totp.code(on.secret(), step + 2)))))
                .isEqualTo(429);
    }

    @Test
    void ownersAndStaff_signInAsBefore_andCantReachIt() throws Exception {
        assertThat(status(login(owner, null))).isEqualTo(200);
        assertThat(status(login(cashier, "123456"))).as("a code sent anyway is ignored").isEqualTo(200);
        assertThat(status(call(owner, null, get("/api/v1/admin/two-step")))).isEqualTo(403);
        assertThat(status(call(owner, null, post("/api/v1/admin/two-step/setup")))).isEqualTo(403);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM two_step_logins WHERE user_id IN (?, ?)", Integer.class,
                owner.getId(), cashier.getId())).isZero();
    }

    /** A 6-digit code that isn't the right one for any step near {@code s}. */
    private static String otherThan(String secret, long s) {
        List<String> near = List.of(Totp.code(secret, s - 1), Totp.code(secret, s), Totp.code(secret, s + 1));
        for (int n = 0; ; n++) {
            String c = String.format("%06d", (Integer.parseInt(near.get(1)) + 500_000 + n) % 1_000_000);
            if (!near.contains(c)) return c;
        }
    }
}
