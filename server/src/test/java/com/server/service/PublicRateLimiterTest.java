package com.server.service;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The public endpoints' spam guard, on a clock the test moves. Keys with different
 * windows share one map: tidying it up must never forget a key's attempts while
 * they're still inside that key's own window.
 */
class PublicRateLimiterTest {

    private static final long MINUTE = 60_000;
    private static final long HOUR = 60 * MINUTE;
    private static final long DAY = 24 * HOUR;

    private long now = 1_000_000_000L;
    private final PublicRateLimiter limiter = new PublicRateLimiter(() -> now);

    @Test
    void aKeyIsRefusedOverItsLimit_untilItsWindowHasPassed() {
        for (int i = 0; i < 5; i++) assertThat(limiter.allow("access:ip:a", 5, HOUR)).isTrue();
        assertThat(limiter.allow("access:ip:a", 5, HOUR)).isFalse();
        // Other keys are counted on their own.
        assertThat(limiter.allow("access:ip:b", 5, HOUR)).isTrue();
        now += HOUR - 1;
        assertThat(limiter.allow("access:ip:a", 5, HOUR)).isFalse();
        now += 2;
        assertThat(limiter.allow("access:ip:a", 5, HOUR)).isTrue();
    }

    @Test
    void aLockOutLastsItsFullTimeAfterTheLastAttempt() {
        // Three wrong passwords, the last one 10 minutes after the first.
        assertThat(limiter.allowUntilLocked("login:email:a", 3, 15 * MINUTE)).isTrue();
        now += 5 * MINUTE;
        assertThat(limiter.allowUntilLocked("login:email:a", 3, 15 * MINUTE)).isTrue();
        now += 5 * MINUTE;
        assertThat(limiter.allowUntilLocked("login:email:a", 3, 15 * MINUTE)).isTrue();
        assertThat(limiter.allowUntilLocked("login:email:a", 3, 15 * MINUTE)).isFalse();
        // 15 minutes after the first one it's still locked: the lock counts from the last.
        now += 6 * MINUTE;
        assertThat(limiter.allowUntilLocked("login:email:a", 3, 15 * MINUTE)).isFalse();
        now += 9 * MINUTE + 1;
        // Then it starts from zero: three more tries.
        for (int i = 0; i < 3; i++) assertThat(limiter.allowUntilLocked("login:email:a", 3, 15 * MINUTE)).isTrue();
        assertThat(limiter.allowUntilLocked("login:email:a", 3, 15 * MINUTE)).isFalse();
    }

    @Test
    void aSignInThatWorksIsTakenBack() {
        limiter.allowUntilLocked("login:email:b", 3, 15 * MINUTE);
        limiter.allowUntilLocked("login:email:b", 3, 15 * MINUTE);
        limiter.allowUntilLocked("login:email:b", 3, 15 * MINUTE);
        limiter.forget("login:email:b"); // the third one was the right password
        assertThat(limiter.allowUntilLocked("login:email:b", 3, 15 * MINUTE)).isTrue();
        assertThat(limiter.allowUntilLocked("login:email:b", 3, 15 * MINUTE)).isFalse();
    }

    @Test
    void manyOneMinuteKeys_neverClearTheContactFormsLimits() {
        // The Contact form's limits, used up: 5 per network an hour, 3 per number a day.
        for (int i = 0; i < 5; i++) limiter.allow("access:ip:x", 5, HOUR);
        for (int i = 0; i < 3; i++) limiter.allow("access:phone:9876543210", 3, DAY);
        assertThat(limiter.allow("access:ip:x", 5, HOUR)).isFalse();
        assertThat(limiter.allow("access:phone:9876543210", 3, DAY)).isFalse();

        // 20,001 visitors' host lookups (a one-minute window), then ten quiet minutes.
        for (int i = 0; i < 20_001; i++) limiter.allow("host:" + i, 300, MINUTE);
        now += 10 * MINUTE;
        // The next lookup tidies the map: the stale lookups go, the form's limits stay.
        assertThat(limiter.allow("host:y", 300, MINUTE)).isTrue();
        assertThat(limiter.size()).isLessThan(10);
        assertThat(limiter.allow("access:ip:x", 5, HOUR)).isFalse();
        assertThat(limiter.allow("access:phone:9876543210", 3, DAY)).isFalse();
    }

    @Test
    void manyOneHourKeys_neverClearADayKey() {
        for (int i = 0; i < 3; i++) limiter.allow("access:phone:9876543210", 3, DAY);
        for (int i = 0; i < 20_001; i++) limiter.allow("access:ip:" + i, 5, HOUR);
        now += 2 * HOUR;
        assertThat(limiter.allow("access:ip:new", 5, HOUR)).isTrue();
        assertThat(limiter.size()).isLessThan(10);
        assertThat(limiter.allow("access:phone:9876543210", 3, DAY)).isFalse();
        // Its own window still ends: a day later the number may send again.
        now += DAY;
        assertThat(limiter.allow("access:phone:9876543210", 3, DAY)).isTrue();
    }

    @Test
    void neverMoreThanItsLimitOfKeys_theOneClosestToItsEndGoesFirst() {
        // A lock-out, then a flood of visitors all inside their one-minute window at once.
        for (int i = 0; i < 3; i++) limiter.allowUntilLocked("login:account:a", 3, 15 * MINUTE);
        for (int i = 0; i < 30_000; i++) {
            limiter.allow("host:" + i, 300, MINUTE);
            if (i % 1_000 == 0) now += 1; // a little later each time: the oldest end first
        }
        assertThat(limiter.size()).isEqualTo(PublicRateLimiter.MAX_KEYS);
        assertThat(limiter.allowUntilLocked("login:account:a", 3, 15 * MINUTE)).isFalse();
        // The newest visitors are still counted; the oldest made room for them.
        for (int i = 0; i < 299; i++) assertThat(limiter.allow("host:29999", 300, MINUTE)).isTrue();
        assertThat(limiter.allow("host:29999", 300, MINUTE)).isFalse();
    }
}
