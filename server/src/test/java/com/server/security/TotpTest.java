package com.server.security;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;

/** The codes authenticator apps make: RFC 6238's own test values (SHA-1), cut to 6 digits as the apps show them. */
class TotpTest {

    /** RFC 6238 appendix B's SHA-1 secret, "12345678901234567890", in Base32. */
    private static final String RFC_SECRET = "GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ";

    @Test
    void base32_isRfc4648() {
        assertThat(Totp.base32("12345678901234567890".getBytes(StandardCharsets.US_ASCII))).isEqualTo(RFC_SECRET);
        assertThat(new String(Totp.unbase32(RFC_SECRET), StandardCharsets.US_ASCII)).isEqualTo("12345678901234567890");
        assertThat(Totp.unbase32(Totp.newSecret())).hasSize(20);
    }

    @Test
    void codes_matchRfc6238() {
        assertThat(Totp.code(RFC_SECRET, Totp.step(59))).isEqualTo("287082");
        assertThat(Totp.code(RFC_SECRET, Totp.step(1111111109))).isEqualTo("081804");
        assertThat(Totp.code(RFC_SECRET, Totp.step(1111111111))).isEqualTo("050471");
        assertThat(Totp.code(RFC_SECRET, Totp.step(1234567890))).isEqualTo("005924");
        assertThat(Totp.code(RFC_SECRET, Totp.step(2000000000))).isEqualTo("279037");
    }

    @Test
    void aCodeMatches_oneStepEitherSide_andOnlyAfterTheLastOneTaken() {
        long now = Totp.step(2000000000);
        assertThat(Totp.match(RFC_SECRET, Totp.code(RFC_SECRET, now - 1), now, null)).isEqualTo(now - 1);
        assertThat(Totp.match(RFC_SECRET, Totp.code(RFC_SECRET, now + 1), now, null)).isEqualTo(now + 1);
        assertThat(Totp.match(RFC_SECRET, Totp.code(RFC_SECRET, now + 2), now, null)).isNull();
        assertThat(Totp.match(RFC_SECRET, Totp.code(RFC_SECRET, now), now, now)).as("taken already").isNull();
        assertThat(Totp.match(RFC_SECRET, "12345", now, null)).isNull();
        assertThat(Totp.uri("Munim", "admin@munim.example.com", RFC_SECRET))
                .isEqualTo("otpauth://totp/Munim:admin%40munim.example.com?secret=" + RFC_SECRET + "&issuer=Munim&algorithm=SHA1&digits=6&period=30");
    }
}
