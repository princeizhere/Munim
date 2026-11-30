package com.server.multifirm;

import com.server.security.JwtCookies;
import com.server.security.JwtTokenProvider;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletResponse;

import javax.crypto.SecretKey;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Arrays;
import java.util.Base64;
import java.util.Date;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** The session cookie: its header, when the shared domain applies, and which of several tokens counts. */
class JwtCookiesTest {

    private static final byte[] KEY = randomKey();
    private static final byte[] OTHER_KEY = randomKey();

    private final JwtTokenProvider tokens = new JwtTokenProvider(Base64.getEncoder().encodeToString(KEY), 3_600_000);

    private static byte[] randomKey() {
        byte[] key = new byte[64];
        new SecureRandom().nextBytes(key);
        return key;
    }

    /** A token for {@code userId} issued at {@code issuedAt}, valid for an hour after it. */
    private static String token(long userId, Instant issuedAt, byte[] key) {
        SecretKey secret = Keys.hmacShaKeyFor(key);
        return Jwts.builder().subject(String.valueOf(userId))
                .issuedAt(Date.from(issuedAt))
                .expiration(Date.from(issuedAt.plus(Duration.ofHours(1))))
                .signWith(secret).compact();
    }

    private static String token(long userId, Instant issuedAt) {
        return token(userId, issuedAt, KEY);
    }

    // ───────────────────────────────────────────────────────────── header ──

    @Test
    void header_hostOnly_andWithADomain() {
        assertThat(JwtCookies.header("abc", 86400, "Lax", false, null))
                .isEqualTo("jwt=abc; Path=/; HttpOnly; Max-Age=86400; SameSite=Lax");
        assertThat(JwtCookies.header("abc", 86400, "lax", true, "xyz.com"))
                .isEqualTo("jwt=abc; Path=/; HttpOnly; Max-Age=86400; SameSite=Lax; Secure; Domain=xyz.com");
        // Clearing: empty value, no age. A blank domain is no domain.
        assertThat(JwtCookies.header("", 0, "STRICT", false, " "))
                .isEqualTo("jwt=; Path=/; HttpOnly; Max-Age=0; SameSite=Strict");
        // Anything unknown is Lax, as before.
        assertThat(JwtCookies.header("abc", 60, "whatever", false, null)).contains("; SameSite=Lax");
    }

    @Test
    void sameSiteNone_forcesSecure() {
        assertThat(JwtCookies.header("abc", 60, "none", false, null))
                .isEqualTo("jwt=abc; Path=/; HttpOnly; Max-Age=60; SameSite=None; Secure");
        assertThat(JwtCookies.header("abc", 60, "None", false, "xyz.com"))
                .isEqualTo("jwt=abc; Path=/; HttpOnly; Max-Age=60; SameSite=None; Secure; Domain=xyz.com");
        assertThat(JwtCookies.header("abc", 60, "Lax", false, null)).doesNotContain("Secure");
    }

    // ───────────────────────────────────────────────────── domainApplies ──

    @Test
    void domainApplies_exactAndSubdomains_notOtherHosts_neverWithoutADomain() {
        assertThat(JwtCookies.domainApplies("xyz.com", "xyz.com")).isTrue();
        assertThat(JwtCookies.domainApplies("giriraj.xyz.com", "xyz.com")).isTrue();
        assertThat(JwtCookies.domainApplies("app.xyz.com", "xyz.com")).isTrue();
        // Case and ports don't matter; ".xyz.com" means xyz.com.
        assertThat(JwtCookies.domainApplies("Giriraj.XYZ.com:443", "XYZ.COM")).isTrue();
        assertThat(JwtCookies.domainApplies("giriraj.xyz.com", ".xyz.com")).isTrue();

        assertThat(JwtCookies.domainApplies("evilxyz.com", "xyz.com")).isFalse();
        assertThat(JwtCookies.domainApplies("xyz.com.evil.net", "xyz.com")).isFalse();
        assertThat(JwtCookies.domainApplies("localhost", "xyz.com")).isFalse();
        assertThat(JwtCookies.domainApplies("10.0.0.7", "xyz.com")).isFalse();

        assertThat(JwtCookies.domainApplies("giriraj.xyz.com", "")).isFalse();
        assertThat(JwtCookies.domainApplies("giriraj.xyz.com", "  ")).isFalse();
        assertThat(JwtCookies.domainApplies("giriraj.xyz.com", null)).isFalse();
        assertThat(JwtCookies.domainApplies(null, "xyz.com")).isFalse();
    }

    // ───────────────────────────────────────────────────────────── write ──

    @Test
    void write_insideTheDomain_sharedCookieThenHostOnlyClear() {
        MockHttpServletResponse res = new MockHttpServletResponse();
        JwtCookies.write(res, "giriraj.xyz.com", "abc", 86400, "Lax", true, "xyz.com");

        List<String> headers = res.getHeaders("Set-Cookie");
        assertThat(headers).hasSize(2);
        assertThat(headers.get(0)).startsWith("jwt=abc").contains("Domain=xyz.com");
        assertThat(headers.get(1)).startsWith("jwt=;").doesNotContain("Domain=").contains("Max-Age=0");
        Cookie[] cookies = res.getCookies();
        assertThat(cookies).hasSize(2);
        assertThat(cookies[0].getValue()).isEqualTo("abc");
        assertThat(cookies[0].getDomain()).isEqualTo("xyz.com");
        assertThat(cookies[0].getMaxAge()).isEqualTo(86400);
        assertThat(cookies[1].getValue()).isEmpty();
        assertThat(cookies[1].getDomain()).isNull();
        assertThat(cookies[1].getMaxAge()).isZero();
        assertThat(Arrays.stream(cookies).allMatch(c -> c.isHttpOnly() && c.getSecure() && "/".equals(c.getPath())))
                .isTrue();
    }

    @Test
    void write_outsideTheDomain_orWithNone_oneHostOnlyCookie() {
        MockHttpServletResponse foreign = new MockHttpServletResponse();
        JwtCookies.write(foreign, "my-alb-123.elb.amazonaws.com", "abc", 86400, "Lax", false, "xyz.com");
        assertThat(foreign.getHeaders("Set-Cookie")).hasSize(1);
        assertThat(foreign.getHeader("Set-Cookie")).startsWith("jwt=abc").doesNotContain("Domain=");

        MockHttpServletResponse none = new MockHttpServletResponse();
        JwtCookies.write(none, "giriraj.localhost", "abc", 86400, "Lax", false, "");
        assertThat(none.getHeaders("Set-Cookie")).hasSize(1);
        assertThat(none.getCookies()[0].getDomain()).isNull();
    }

    @Test
    void write_signingOutInsideTheDomain_clearsBothCookies() {
        MockHttpServletResponse res = new MockHttpServletResponse();
        JwtCookies.write(res, "app.xyz.com", "", 0, "Lax", false, "xyz.com");
        Cookie[] cookies = res.getCookies();
        assertThat(cookies).hasSize(2);
        assertThat(cookies[0].getDomain()).isEqualTo("xyz.com");
        assertThat(cookies).allMatch(c -> c.getValue().isEmpty() && c.getMaxAge() == 0);
    }

    // ───────────────────────────────────────────────────────── pickToken ──

    @Test
    void pickToken_theNewestValidOneWins_inEitherOrder() {
        Instant now = Instant.now();
        String older = token(1, now.minus(Duration.ofMinutes(30)));
        String newer = token(2, now.minus(Duration.ofMinutes(1)));
        assertThat(JwtCookies.pickToken(List.of(older, newer), tokens)).isEqualTo(newer);
        assertThat(JwtCookies.pickToken(List.of(newer, older), tokens)).isEqualTo(newer);
        assertThat(JwtCookies.pickToken(List.of(older), tokens)).isEqualTo(older);

        // Issued in the same second: the first one sent.
        Instant second = now.truncatedTo(ChronoUnit.SECONDS);
        String first = token(3, second);
        String same = token(4, second);
        assertThat(JwtCookies.pickToken(List.of(first, same), tokens)).isEqualTo(first);
        assertThat(JwtCookies.pickToken(List.of(same, first), tokens)).isEqualTo(same);
    }

    @Test
    void pickToken_skipsInvalidOnes() {
        Instant now = Instant.now();
        String valid = token(1, now.minus(Duration.ofMinutes(30)));
        // Newer, but signed with another key, or already expired: never chosen.
        String forged = token(2, now, OTHER_KEY);
        String expired = token(3, now.minus(Duration.ofHours(2)));
        assertThat(JwtCookies.pickToken(List.of("not-a-token", valid), tokens)).isEqualTo(valid);
        assertThat(JwtCookies.pickToken(List.of(forged, valid, expired, ""), tokens)).isEqualTo(valid);
        assertThat(tokens.getIssuedAt(valid)).isEqualTo(now.minus(Duration.ofMinutes(30)).truncatedTo(ChronoUnit.SECONDS));
        assertThat(tokens.getIssuedAt(forged)).isNull();
        assertThat(tokens.getIssuedAt(expired)).isNull();
        assertThat(tokens.getIssuedAt("not-a-token")).isNull();
    }

    @Test
    void pickToken_allInvalidOrNone_givesNull() {
        Instant now = Instant.now();
        assertThat(JwtCookies.pickToken(List.of("bad", token(2, now, OTHER_KEY), token(3, now.minus(Duration.ofHours(2)))),
                tokens)).isNull();
        assertThat(JwtCookies.pickToken(List.of(), tokens)).isNull();
        assertThat(JwtCookies.pickToken(null, tokens)).isNull();
    }
}
