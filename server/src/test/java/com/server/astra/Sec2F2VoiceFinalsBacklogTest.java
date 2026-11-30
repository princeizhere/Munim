package com.server.astra;

import com.server.handler.VoiceStreamHandler;
import com.server.service.SarvamLlmParserService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.util.AopTestUtils;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.SoftAssertions.assertSoftly;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

/**
 * N-2 (security review 2, 25 Oct): the per-socket cap MAX_PENDING_UTTERANCES (=8) is enforced in
 * takeFlush (line 560) against {@code u.unfinished.size()} only. releaseFinals (line 632) polls a
 * resolved utterance OUT of {@code unfinished} and then appends its final parse to the serial
 * {@code u.finals} chain (lines 638-648), which runs sendFinal -> parseWithLlmFallback -> a
 * synchronous LLM HTTP call of up to 10 s (SarvamLlmParserService, 10 s timeout). Once an utterance
 * is resolved it no longer counts toward the cap, even though its final parse is still queued or
 * running. A client that flushes (with a transcript) faster than the LLM parses can therefore make
 * the handler admit and queue far more than 8 unfinished finals.
 * <p>
 * Setup (as R2F8): the speech service is faked (attachUpstream injects a fake upstream + listener,
 * so no real STT), and the LLM endpoint is a local HTTP server whose first response blocks on a
 * latch — one slow LLM call. We drive N = 25 flushes, each immediately answered by a transcript so
 * it resolves and queues a final. While the first LLM call is blocked we measure: unfinished size
 * (the capped deque) and the backlog of admitted utterances whose final has not been delivered.
 * Hard 55 s timeout; the latch is released at the end so the chain drains.
 * <p>
 * Correct behaviour: the number of admitted-but-unfinished utterances (queued + running finals)
 * stays within the cap (8) while the LLM is slow.
 * <p>
 * Measured from outside: an admitted flush is one the handler passes on to the speech service (a
 * flush past the cap isn't, and queues nothing). A flush past the cap is still answered by an empty
 * utterance_end, but only right after the utterance before it, so not while the LLM call blocks:
 * it is not counted as backlog. Once the LLM is released, every flush must have exactly one
 * result or utterance_end, in utterance order (the protocol guarantee).
 */
class Sec2F2VoiceFinalsBacklogTest extends R2TestBase {

    @Autowired private SarvamLlmParserService llmBean;

    static void sec(String line) {
        System.out.println("[SEC2 N-2] " + line);
    }

    private int cap() {
        return (int) ReflectionTestUtils.getField(VoiceStreamHandler.class, "MAX_PENDING_UTTERANCES");
    }

    /** Flushed utterances of this socket not yet handed to the finals chain (the capped deque). */
    private int unfinished(Browser b) throws Exception {
        var f = VoiceStreamHandler.class.getDeclaredField("utterances");
        f.setAccessible(true);
        Object u = ((Map<?, ?>) f.get(handler())).get(b.session().getId());
        synchronized (u) {
            return ((Collection<?>) ReflectionTestUtils.getField(u, "unfinished")).size();
        }
    }

    @Test
    void finalsBacklogCanGrowPastTheCapWhileTheLlmIsSlow() {
        assertTimeoutPreemptively(Duration.ofSeconds(55), () -> {
            product(firmA, "Maggi Masala", new BigDecimal("12"), 100);
            int cap = cap();
            int n = 25; // flushes to drive, far above the cap

            // A local LLM endpoint whose FIRST parse blocks on a latch (one slow LLM call).
            CountDownLatch release = new CountDownLatch(1);
            AtomicInteger llmEntered = new AtomicInteger();
            List<String> seen = new CopyOnWriteArrayList<>();
            String url = fakeChatEndpoint(req -> {
                llmEntered.incrementAndGet();
                try {
                    release.await(40, TimeUnit.SECONDS); // first call blocks; later ones find it already released
                } catch (InterruptedException ignored) {
                    Thread.currentThread().interrupt();
                }
                return "[]"; // empty parse -> handler falls back to regex and finishes the utterance
            }, seen);

            SarvamLlmParserService target = AopTestUtils.getUltimateTargetObject(llmBean);
            Object oldKey = ReflectionTestUtils.getField(target, "apiKey");
            Object oldUrl = ReflectionTestUtils.getField(target, "apiUrl");

            Browser b = connect("sec2-2");
            Upstream up = attachUpstream(b);
            try {
                ReflectionTestUtils.setField(target, "apiKey", "sec2-test-key");
                ReflectionTestUtils.setField(target, "apiUrl", url);

                // Flush faster than the LLM parses: each flush closes an (empty) utterance, then a
                // transcript answers it, so it resolves at once, leaves `unfinished`, and queues a
                // final on the serial chain, which is stuck on the first blocked LLM call.
                for (int i = 0; i < n; i++) {
                    fromBrowser(b, "{\"type\":\"flush\"}");
                    up.transcript("paanch maggi " + i);
                }

                // Wait until the first LLM call is actually in flight (the chain is now blocked).
                long end = System.currentTimeMillis() + 10_000;
                while (seen.isEmpty() && System.currentTimeMillis() < end) Thread.sleep(20);

                // Let any trailing finals get queued, then take the measurement.
                Thread.sleep(300);
                int unfinished = unfinished(b);
                int results = b.ofType("result").size();
                int ends = b.ofType("utterance_end").size();
                int delivered = results + ends;
                // Admitted: passed on to the speech service, each with a final parse to come.
                int admitted = (int) up.sent().stream().filter(m -> m.contains("\"flush\"")).count();
                int backlog = admitted - results; // admitted utterances whose final hasn't completed

                sec("cap MAX_PENDING_UTTERANCES = " + cap + "; flushes driven (each with a transcript) = " + n);
                sec("LLM endpoint entered " + llmEntered.get() + "x and is blocked (serial finals chain); first-call requests seen = " + seen.size());
                sec("while the LLM is blocked: unfinished deque = " + unfinished + ", flushes admitted (passed on) = " + admitted
                        + ", finals delivered = " + delivered + " (results " + results + " + utterance_end " + ends + ")");
                sec("=> admitted-but-unfinished finals (queued + running) = " + backlog + " vs cap " + cap
                        + "  -> " + (backlog > cap ? "EXCEEDS the cap by " + (backlog - cap) : "within the cap"));
                sec("expected (secure): admitted-but-unfinished stays <= " + cap);

                // The protocol still holds: once the LLM answers, every flush gets exactly one
                // result or utterance_end, in utterance order.
                release.countDown();
                long drained = System.currentTimeMillis() + 20_000;
                while (b.ofType("result").size() + b.ofType("utterance_end").size() < n && System.currentTimeMillis() < drained) {
                    Thread.sleep(20);
                }
                Thread.sleep(200); // nothing more should come
                List<Integer> answered = b.received().stream()
                        .filter(m -> "result".equals(m.path("type").asString()) || "utterance_end".equals(m.path("type").asString()))
                        .map(m -> m.path("utterance").asInt()).toList();
                List<Integer> expected = java.util.stream.IntStream.rangeClosed(1, n).boxed().toList();
                sec("after the LLM is released: flushes answered (utterance numbers, in order) = " + answered
                        + "; LLM calls in all = " + seen.size());

                assertSoftly(s -> {
                    s.assertThat(seen.size()).as("the LLM was reached and is slow").isGreaterThanOrEqualTo(1);
                    s.assertThat(backlog).as("admitted-but-unfinished finals (queued + running) vs the cap").isLessThanOrEqualTo(cap);
                    s.assertThat(answered).as("every flush answered once, in order").isEqualTo(expected);
                });
            } finally {
                release.countDown();
                ReflectionTestUtils.setField(target, "apiKey", oldKey);
                ReflectionTestUtils.setField(target, "apiUrl", oldUrl);
            }
        });
    }
}
