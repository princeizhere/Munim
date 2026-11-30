package com.server.multifirm;

import com.server.security.JwtCookies;
import com.server.security.JwtTokenProvider;
import com.server.security.SessionRevocations;
import io.jsonwebtoken.ExpiredJwtException;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.Date;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * A1 (Part A #1): JwtCookies.pickToken reads a token's issue time (guarded parse) and then
 * parses it again for its sid (unguarded). A token that expires between the two parses
 * throws ExpiredJwtException out of pickToken.
 */
class VerifyJwtExpiryBoundaryTest {

    private static final byte[] KEY = randomKey();

    private static byte[] randomKey() {
        byte[] key = new byte[64];
        new SecureRandom().nextBytes(key);
        return key;
    }

    private static String token(Instant issuedAt, Instant expiresAt, String sid) {
        return Jwts.builder().subject("1").claim("sid", sid)
                .issuedAt(Date.from(issuedAt)).expiration(Date.from(expiresAt))
                .signWith(Keys.hmacShaKeyFor(KEY)).compact();
    }

    /**
     * A real provider whose getSid waits until {@code expiresAt} has passed and only then
     * parses: the token was valid for getIssuedAt and is expired for getSid, as at the boundary.
     */
    private static final class SlowSidProvider extends JwtTokenProvider {
        final AtomicReference<Instant> expiresAt = new AtomicReference<>();

        SlowSidProvider() {
            super(Base64.getEncoder().encodeToString(KEY), 3_600_000);
        }

        @Override
        public String getSid(String token) {
            Instant until = expiresAt.get();
            while (until != null && !Instant.now().isAfter(until.plusMillis(20))) {
                try {
                    Thread.sleep(10);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException(e);
                }
            }
            return super.getSid(token);
        }
    }

    /** (a) Precondition, not the bug itself: getSid has no guard, so an expired token throws. */
    @Test
    void precondition_getSidOnAnExpiredTokenThrowsExpiredJwtException() {
        JwtTokenProvider tokens = new JwtTokenProvider(Base64.getEncoder().encodeToString(KEY), 3_600_000);
        Instant now = Instant.now();
        String expired = token(now.minus(Duration.ofHours(2)), now.minus(Duration.ofHours(1)), "sid-a");
        assertThat(tokens.getIssuedAt(expired)).isNull(); // the guarded parse says "invalid"
        assertThatThrownBy(() -> tokens.getSid(expired)).isInstanceOf(ExpiredJwtException.class);
    }

    /**
     * (b) The bug: a token that is valid when its issue time is read and expired a moment
     * later when its sid is read. Correct behaviour: pickToken doesn't throw (the token
     * counts as signed out, or is returned and then rejected downstream).
     */
    @Test
    void pickTokenDoesNotThrowWhenTheChosenTokenExpiresBetweenItsTwoParses() {
        SlowSidProvider tokens = new SlowSidProvider();
        SessionRevocations revocations = Mockito.mock(SessionRevocations.class);
        Mockito.when(revocations.isRevoked(Mockito.any())).thenReturn(false);

        Instant now = Instant.now();
        // JWT times are whole seconds; this expiry is 1-2 s away, so the token is valid right now.
        Instant expiresAt = now.plusSeconds(2).truncatedTo(ChronoUnit.SECONDS);
        String boundary = token(now.minus(Duration.ofMinutes(5)), expiresAt, "sid-b");
        assertThat(tokens.getIssuedAt(boundary)).as("valid when its issue time is read").isNotNull();
        tokens.expiresAt.set(expiresAt);

        Throwable thrown = null;
        String picked = null;
        try {
            picked = JwtCookies.pickToken(List.of(boundary), tokens, revocations);
        } catch (Throwable t) {
            thrown = t;
        }
        System.out.println("[VERIFY A1-b] pickToken at the expiry boundary -> "
                + (thrown != null ? "threw " + thrown.getClass().getName() + ": " + thrown.getMessage() : "returned " + picked));
        assertThat(thrown).as("pickToken must not throw at the expiry boundary").isNull();
    }

    /** (b') Same, without revocations (the 2-arg pickToken): getSid is never called, so no throw. */
    @Test
    void control_pickTokenWithoutRevocationsNeverReadsTheSid() {
        SlowSidProvider tokens = new SlowSidProvider();
        Instant now = Instant.now();
        Instant expiresAt = now.plusSeconds(2).truncatedTo(ChronoUnit.SECONDS);
        String boundary = token(now.minus(Duration.ofMinutes(5)), expiresAt, "sid-c");
        tokens.expiresAt.set(expiresAt);
        assertThat(JwtCookies.pickToken(List.of(boundary), tokens)).isEqualTo(boundary);
    }
}
