package com.server.ai;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.server.ResponseStatusException;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * S-H8, S-M16 (security review 30 Oct 2026): how many voice sockets and paid readings run at once
 * is limited (AiUsage), for everyone together and, for sockets, per person. Past a limit the person
 * is told in plain words. No firm has a limit of its own (owner, 31 Oct 2026).
 */
class AiUsageTest {

    private static AiUsage usage(int perUser, int atOnce, int callsAtOnce) {
        AiUsage u = new AiUsage();
        ReflectionTestUtils.setField(u, "voicePerUser", perUser);
        ReflectionTestUtils.setField(u, "voiceAtOnce", atOnce);
        ReflectionTestUtils.setField(u, "callsAtOnce", callsAtOnce);
        ReflectionTestUtils.setField(u, "slotWaitMs", 100L);
        u.init();
        return u;
    }

    @Test
    void readingsHaveNoDailyLimit() {
        AiUsage u = usage(5, 200, 16);
        AtomicInteger made = new AtomicInteger();
        for (int i = 0; i < 1000; i++) u.call(made::incrementAndGet);
        assertThat(made).hasValue(1000);
    }

    @Test
    void readingsAtOnce_areHeldToTheLimit_andOneWithNoPlaceIsToldToTryAgain() throws Exception {
        AiUsage u = usage(5, 200, 1);
        CountDownLatch started = new CountDownLatch(1), finish = new CountDownLatch(1);
        CompletableFuture<String> first = CompletableFuture.supplyAsync(() -> u.call(() -> {
            started.countDown();
            try {
                finish.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return "first";
        }));
        assertThat(started.await(5, TimeUnit.SECONDS)).isTrue();

        AtomicInteger made = new AtomicInteger();
        assertThatThrownBy(() -> u.call(made::incrementAndGet))
                .isInstanceOfSatisfying(ResponseStatusException.class, e -> {
                    assertThat(e.getStatusCode()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
                    assertThat(e.getReason()).isEqualTo(AiUsage.CALLS_BUSY);
                });
        assertThat(made).as("the refused reading never reached the provider").hasValue(0);
        finish.countDown();
        assertThat(first.get(5, TimeUnit.SECONDS)).isEqualTo("first");

        // Its place is free again.
        assertThat(u.call(() -> "next")).isEqualTo("next");
    }

    @Test
    void aFailedReadingFreesItsPlace() {
        AiUsage u = usage(5, 200, 1);
        assertThatThrownBy(() -> u.call(() -> {
            throw new IllegalStateException("provider down");
        })).hasMessage("provider down");
        assertThat(u.call(() -> "read")).isEqualTo("read");
    }

    @Test
    void voiceSocketsAtOnce_perPersonAndInAll() {
        AiUsage u = usage(2, 4, 16);
        assertThat(u.openVoice(1L)).isNull();
        assertThat(u.openVoice(1L)).isNull();
        assertThat(u.openVoice(1L)).as("a third for the same person").isEqualTo(AiUsage.VOICE_USER_BUSY);
        assertThat(u.openVoice(2L)).isNull();
        assertThat(u.openVoice(3L)).isNull();
        assertThat(u.openVoice(4L)).as("a fifth in all").isEqualTo(AiUsage.VOICE_ALL_BUSY);

        u.closeVoice(1L);
        assertThat(u.openVoice(4L)).as("one closed: there is room again").isNull();
        assertThat(u.openVoice(1L)).as("all four places taken again").isEqualTo(AiUsage.VOICE_ALL_BUSY);
        u.closeVoice(4L);
        assertThat(u.openVoice(1L)).isNull();
    }

    @Test
    void everyRefusal_fitsInAWebSocketCloseReason() {
        for (String reason : new String[]{AiUsage.VOICE_USER_BUSY, AiUsage.VOICE_ALL_BUSY}) {
            assertThat(reason.getBytes(java.nio.charset.StandardCharsets.UTF_8).length).as(reason).isLessThanOrEqualTo(123);
        }
    }
}
