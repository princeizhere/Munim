package com.server.multifirm;

import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;

import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ThreadLocalRandom;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * B1-1: POST /api/v1/auth/login has no rate limit. Correct behaviour: repeated wrong
 * passwords for one account (from one visitor) are eventually refused with 429.
 */
class VerifyLoginRateLimitTest extends MultiFirmTestBase {

    private static final int ATTEMPTS = 60;

    /** This test's own address: every attempt counts against it, and other tests sign in too. */
    private final String ip = "198.51.100." + ThreadLocalRandom.current().nextInt(1, 255);

    @Test
    void manyWrongPasswordsForOneAccountAreEventuallyRefusedWith429() throws Exception {
        Map<Integer, Integer> counts = new TreeMap<>();
        long start = System.currentTimeMillis();
        for (int i = 0; i < ATTEMPTS; i++) {
            int status = mvc.perform(post("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON)
                    .with(r -> { r.setRemoteAddr(ip); return r; })
                    .content(json.writeValueAsString(Map.of("email", owner.getEmail(), "password", "wrong-" + i))))
                    .andReturn().getResponse().getStatus();
            counts.merge(status, 1, Integer::sum);
        }
        // The right password still works afterwards (nothing locked the account either).
        int good = mvc.perform(post("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("email", owner.getEmail(), "password", "secret123"))))
                .andReturn().getResponse().getStatus();
        System.out.println("[VERIFY B1-1] " + ATTEMPTS + " wrong-password logins in "
                + (System.currentTimeMillis() - start) + " ms -> status counts " + counts
                + " | then the right password -> " + good);
        assertThat(counts).as("status counts for " + ATTEMPTS + " wrong passwords").containsKey(429);
    }
}
