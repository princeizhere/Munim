package com.server.astra;

import tools.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.SoftAssertions.assertSoftly;

/**
 * R2-9: after a flush with nothing heard yet, VoiceStreamHandler waits FLUSH_ANSWER_WAIT_MS (2 s,
 * line 77) for the speech service's transcript. If none comes, noAnswer (lines 337-342) drops the
 * utterance from the waiting list and finishes it as empty: "utterance_end" (line 364). A transcript
 * that arrives later finds nothing waiting in onTranscript (line 655) and is added to the OPEN
 * utterance (u.open, lines 661-665), i.e. the next one.
 * <p>
 * The speech service is faked as in AS-11. "paanch maggi" is said, then a pause (flush); its
 * transcript arrives 2.6 s after the flush. Then the next pause (flush) closes utterance 2.
 * <p>
 * Correct behaviour: utterance 1's late words never show up under utterance 2 (as a transcript,
 * interim or final result). The timeout reports utterance 1 as unresolved rather than empty, or its
 * late transcript is dropped/attributed to utterance 1.
 */
class R2F9FlushTimeoutLateTranscriptTest extends R2TestBase {

    @Test
    void aTranscriptLaterThanTheWaitIsNotGivenToTheNextUtterance() throws Exception {
        product(firmA, "Maggi Masala", new BigDecimal("12"), 100);
        Browser b = connect("r2-9");
        Upstream u = attachUpstream(b);

        long t0 = System.currentTimeMillis();
        fromBrowser(b, "{\"audio\":{\"data\":\"AAAA\",\"encoding\":\"audio/wav\",\"sample_rate\":16000}}"); // "paanch maggi"
        u.speech();                                                                                         // Sarvam hears speech
        fromBrowser(b, "{\"type\":\"flush\"}");                                                             // the pause: utterance 1 ends
        waitFor(b, "utterance_end", 4000);
        long endAt = System.currentTimeMillis() - t0;
        List<String> beforeLate = new ArrayList<>(b.types());
        Thread.sleep(Math.max(0, 2600 - (System.currentTimeMillis() - t0)));
        u.transcript("paanch maggi");                                                                       // utterance 1's transcript, late
        waitFor(b, "interim_result", 2000);
        List<String> afterLate = new ArrayList<>(b.types());

        fromBrowser(b, "{\"type\":\"flush\"}");                                                             // next pause: utterance 2 ends
        waitFor(b, "result", 3000);

        List<JsonNode> u2 = new ArrayList<>();
        for (JsonNode m : b.received()) if (m.path("utterance").asInt() == 2) u2.add(m);
        r2(9, "browser got " + beforeLate + " by " + endAt + " ms after the flush (utterance 1 reported finished, empty)");
        r2(9, "late transcript at ~2600 ms -> browser now has " + afterLate);
        r2(9, "after the next flush: " + b.types() + "; interim=" + products(b.ofType("interim_result"))
                + " final=" + products(b.ofType("result")));
        r2(9, "messages labelled utterance 2: " + u2 + " | expected none carrying \"paanch maggi\"");

        assertSoftly(s -> {
            s.assertThat(u2.stream().noneMatch(m -> m.toString().toLowerCase().contains("maggi")))
                    .as("utterance 1's words reported as utterance 2").isTrue();
            s.assertThat(products(b.ofType("result"))).as("final results").doesNotContain("u2:");
        });
    }
}
