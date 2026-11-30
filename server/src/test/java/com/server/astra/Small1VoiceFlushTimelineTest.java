package com.server.astra;

import tools.jackson.databind.JsonNode;
import com.server.ai.SpeechStream;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.net.URI;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.SoftAssertions.assertSoftly;

/**
 * Small check 1 (27 Oct 2026): voice flushes against live Sarvam lost whole phrases. Sarvam sends
 * one transcript per utterance from its own end-of-speech detection; when that comes before the
 * browser's flush, the flush is never answered. The handler used to end such an utterance
 * unresolved and keep it first in line for 6 s, so it took the NEXT utterance's transcript as its
 * late answer and dropped it, and so on down the line.
 * <p>
 * These replay the timelines measured live on 27 Oct 2026 (runs A and B against Sarvam: when
 * each flush went and when Sarvam's transcript reached the server, relative to it), with the
 * pauses between utterances shortened to at most 2.5 s (still past the 2 s wait). The fake speech
 * service is the one of AS-11 / R2-9.
 * <p>
 * Correct: every flush gets exactly one final, in order, with its own words; none unresolved,
 * nothing dropped as late, and no interim_result for an utterance after its flush.
 */
class Small1VoiceFlushTimelineTest extends R2TestBase {

    /** One utterance: its words, and when Sarvam's transcript came relative to its flush (null: never). */
    private record Said(String words, Integer transcriptAfterFlushMs) {}

    private static void say(String line) {
        System.out.println("[SMALL-1] " + line);
    }

    /**
     * Plays the utterances: flush n at {@code flushAt[n]}, its transcript at flushAt + offset.
     * Returns, per utterance, how many browser messages there were when its flush went.
     */
    private Map<Integer, Integer> play(Browser b, Upstream u, long[] flushAt, List<Said> said) throws Exception {
        record Event(long at, int utterance, boolean flush) {}
        List<Event> events = new ArrayList<>();
        for (int i = 0; i < said.size(); i++) {
            events.add(new Event(flushAt[i], i + 1, true));
            Integer off = said.get(i).transcriptAfterFlushMs();
            if (off != null) events.add(new Event(flushAt[i] + off, i + 1, false));
        }
        events.sort((x, y) -> Long.compare(x.at(), y.at()));
        Map<Integer, Integer> atFlush = new HashMap<>();
        long t0 = System.currentTimeMillis();
        for (Event e : events) {
            long wait = t0 + e.at() - System.currentTimeMillis();
            if (wait > 0) Thread.sleep(wait);
            if (e.flush()) {
                fromBrowser(b, "{\"audio\":{\"data\":\"AAAA\",\"encoding\":\"audio/wav\",\"sample_rate\":16000}}");
                atFlush.put(e.utterance(), b.received().size());
                fromBrowser(b, "{\"type\":\"flush\"}");
            } else {
                u.transcript(said.get(e.utterance() - 1).words());
            }
        }
        return atFlush;
    }

    /** Waits for one final per utterance (plus a little for anything late), then checks each. */
    private void check(String run, Browser b, Map<Integer, Integer> atFlush, List<Said> said) throws Exception {
        long end = System.currentTimeMillis() + 9000;
        while (System.currentTimeMillis() < end && finals(b).size() < said.size()) Thread.sleep(20);
        Thread.sleep(800); // a late_transcript, a second final or a stray interim would show by now

        List<JsonNode> finals = finals(b);
        int resolved = 0, lost = 0, misplaced = 0;
        for (int n = 1; n <= said.size(); n++) {
            String words = said.get(n - 1).words();
            JsonNode f = finalOf(b, n);
            boolean ok = f != null && "result".equals(f.path("type").asString()) && !f.path("unresolved").asBoolean()
                    && f.path("text").asString().equals(words);
            if (ok) resolved++;
            if (f == null || !f.path("text").asString().contains(words)) {
                boolean elsewhere = finals.stream().anyMatch(m -> m.path("text").asString().contains(words));
                if (elsewhere) misplaced++;
                else lost++;
            }
            say(run + " utterance " + n + " \"" + words + "\" -> " + (f == null ? "no final" : f.toString()));
        }
        List<JsonNode> late = b.ofType("late_transcript");
        say(run + ": " + resolved + "/" + said.size() + " resolved with their own words, " + lost + " lost, "
                + misplaced + " under another utterance, " + late.size() + " dropped as late " + late);

        assertSoftly(s -> {
            s.assertThat(finals).as(run + ": one final per flush").hasSize(said.size());
            List<Integer> order = finals.stream().map(m -> m.path("utterance").asInt()).toList();
            s.assertThat(order).as(run + ": finals in utterance order").isSorted();
            s.assertThat(late).as(run + ": transcripts dropped as late").isEmpty();
            for (int n = 1; n <= said.size(); n++) {
                JsonNode f = finalOf(b, n);
                s.assertThat(f).as(run + ": utterance " + n + " has a final").isNotNull();
                if (f == null) continue;
                s.assertThat(f.path("type").asString()).as(run + ": utterance " + n).isEqualTo("result");
                s.assertThat(f.path("unresolved").asBoolean()).as(run + ": utterance " + n + " unresolved").isFalse();
                s.assertThat(f.path("text").asString()).as(run + ": utterance " + n + "'s words").isEqualTo(said.get(n - 1).words());
                // No interim for an utterance once its flush has gone.
                List<JsonNode> received = b.received();
                for (int i = atFlush.get(n); i < received.size(); i++) {
                    JsonNode m = received.get(i);
                    s.assertThat("interim_result".equals(m.path("type").asString()) && m.path("utterance").asInt() == n)
                            .as(run + ": interim_result for utterance " + n + " after its flush: " + m).isFalse();
                }
            }
        });
    }

    private static List<JsonNode> finals(Browser b) {
        return b.received().stream().filter(m -> {
            String t = m.path("type").asString();
            return "result".equals(t) || "utterance_end".equals(t);
        }).toList();
    }

    private static JsonNode finalOf(Browser b, int n) {
        List<JsonNode> mine = finals(b).stream().filter(m -> m.path("utterance").asInt() == n).toList();
        return mine.size() == 1 ? mine.get(0) : null;
    }

    /** The flush times: each gap as measured, at most {@code cap} ms. */
    private static long[] flushTimes(long[] measured, long cap) {
        long[] at = new long[measured.length];
        at[0] = 300;
        for (int i = 1; i < measured.length; i++) at[i] = at[i - 1] + Math.min(cap, measured[i] - measured[i - 1]);
        return at;
    }

    @Test
    void runA_transcriptsBeforeAndAfterTheirFlush_allResolve() throws Exception {
        Browser b = connect("small1-a");
        Upstream u = attachUpstream(b);
        // run-A-2026-10-27T11-23-17: flushes at 2664, 6273, 12185, 16657, 24618, 28642 ms; Sarvam's
        // transcript reached the server +19, -13, +139, -154, +159, +159 ms from its flush.
        List<Said> said = List.of(
                new Said("Do kilo aata.", 19),
                new Said("Ek Maggi.", -13),
                new Said("2 kg aata, ek Maggi aur dhaai kg chini.", 139),
                new Said("Paanch packet tata namak,", -154),
                new Said("3 kg chini, 2 packet Maggi, 1 bori aata aur 4 packet tata namak.", 159),
                new Said("Dhaai kilo chini,", 159));
        long[] at = flushTimes(new long[]{2664, 6273, 12185, 16657, 24618, 28642}, 2500);
        check("run-A", b, play(b, u, at, said), said);
    }

    @Test
    void runB_transcriptsJustBeforeTheFlush_allResolve() throws Exception {
        Browser b = connect("small1-b");
        Upstream u = attachUpstream(b);
        // run-B-2026-10-27T11-24-25: flushes at 2665, 4472, 7753, 9593, 11816, 15929 ms; transcripts
        // -10, -9, +32, -27, +153, +171 ms from the flush.
        List<Said> said = List.of(
                new Said("Ek body aata.", -10),
                new Said("Do Maggi.", -9),
                new Said("3 kg chini aur ek taata namak.", 32),
                new Said("Chaar Maggi.", -27),
                new Said("Deeda kilo chini,", 153),
                new Said("2 kg aata, ek Maggi aur 2.5 kg chini.", 171));
        long[] at = flushTimes(new long[]{2665, 4472, 7753, 9593, 11816, 15929}, 2500);
        check("run-B", b, play(b, u, at, said), said);
    }

    /**
     * An utterance with nothing heard (a cough, which Sarvam never signals as speech): it ends empty
     * after its 2 s wait, not unresolved (nothing was said; 31 Oct 2026). The next utterance's
     * transcript, coming after the next flush, is the next utterance's, never the earlier one's late
     * answer.
     */
    @Test
    void nothingHeard_endsEmpty_andNeverTakesTheNextUtterancesWords() throws Exception {
        Browser b = connect("small1-c");
        Upstream u = attachUpstream(b);
        fromBrowser(b, "{\"type\":\"flush\"}");                       // utterance 1: a cough, Sarvam sends nothing
        waitFor(b, "utterance_end", 4000);
        JsonNode first = b.ofType("utterance_end").isEmpty() ? null : b.ofType("utterance_end").get(0);
        fromBrowser(b, "{\"type\":\"flush\"}");                       // utterance 2 ends
        Thread.sleep(150);
        u.transcript("Do Maggi.");                                    // ...and Sarvam answers it
        waitForCount(b, "result", 1, 3000);
        Thread.sleep(300);
        // Utterance 3: its words come before its flush, as Sarvam often sends them.
        u.transcript("Teen kilo chini.");
        Thread.sleep(20);
        fromBrowser(b, "{\"type\":\"flush\"}");
        waitForCount(b, "result", 2, 3000);
        Thread.sleep(300);

        say("nothing heard: " + b.types());
        assertSoftly(s -> {
            s.assertThat(first).as("utterance 1 ends").isNotNull();
            if (first != null) {
                s.assertThat(first.path("utterance").asInt()).isEqualTo(1);
                s.assertThat(first.path("unresolved").asBoolean()).as("nothing was said: no warning").isFalse();
            }
            s.assertThat(b.ofType("late_transcript")).as("dropped as utterance 1's late answer").isEmpty();
            List<JsonNode> results = b.ofType("result");
            s.assertThat(results).hasSize(2);
            if (results.size() == 2) {
                s.assertThat(results.get(0).path("utterance").asInt()).isEqualTo(2);
                s.assertThat(results.get(0).path("text").asString()).isEqualTo("Do Maggi.");
                s.assertThat(results.get(1).path("utterance").asInt()).isEqualTo(3);
                s.assertThat(results.get(1).path("text").asString()).isEqualTo("Teen kilo chini.");
                s.assertThat(results.get(1).path("unresolved").asBoolean()).isFalse();
            }
        });
    }

    /**
     * The phrase lost live on 31 Oct 2026, as measured against Sarvam that day: a beep (no speech
     * signalled, no answer) was flushed; its 2 s wait ran out; then each phrase's words came 80-290 ms
     * before its own flush, after Sarvam's speech signals. The beep's utterance stayed first in line
     * for a late answer, so it took the next phrase's words for it and dropped them ("A phrase wasn't
     * heard in time"), and the phrase after that the same way. Now the beep ends empty and leaves the
     * line at once: every phrase is its own utterance's, and nothing is unresolved.
     */
    @Test
    void aBeepFlushed_thenPhrasesWhoseWordsComeBeforeTheirFlush_noneLost() throws Exception {
        Browser b = connect("small1-e");
        Upstream u = attachUpstream(b);
        fromBrowser(b, "{\"audio\":{\"data\":\"AAAA\",\"encoding\":\"audio/wav\",\"sample_rate\":16000}}"); // the beep
        fromBrowser(b, "{\"type\":\"flush\"}");                       // utterance 1: Sarvam signals nothing, sends nothing
        Thread.sleep(2500);
        u.speech();                                                   // utterance 2 is said
        u.transcript("Do Maggi aur ek kilo chini.");
        Thread.sleep(80);
        fromBrowser(b, "{\"type\":\"flush\"}");
        Thread.sleep(2500);
        u.speech();                                                   // utterance 3
        u.transcript("Five star 10 wala paanch");
        Thread.sleep(290);
        fromBrowser(b, "{\"type\":\"flush\"}");
        waitForCount(b, "result", 2, 3000);
        Thread.sleep(800);

        say("beep then phrases: " + b.types());
        assertSoftly(s -> {
            JsonNode beep = finalOf(b, 1);
            s.assertThat(beep).as("utterance 1 has one final").isNotNull();
            if (beep != null) {
                s.assertThat(beep.path("type").asString()).isEqualTo("utterance_end");
                s.assertThat(beep.path("unresolved").asBoolean()).as("nothing was said: no warning").isFalse();
            }
            s.assertThat(b.ofType("late_transcript")).as("words dropped as a late answer").isEmpty();
            List<JsonNode> results = b.ofType("result");
            s.assertThat(results).extracting(m -> m.path("utterance").asInt() + ": " + m.path("text").asString())
                    .containsExactly("2: Do Maggi aur ek kilo chini.", "3: Five star 10 wala paanch");
            s.assertThat(finals(b)).as("nothing unresolved").noneMatch(m -> m.path("unresolved").asBoolean());
        });
    }

    /**
     * A service that answers every flush (OpenAI: each commit): a slow answer still comes, in turn,
     * so while the service is connected it is waited for (the page is told: hearing) and then
     * delivered as that utterance's, once, never given to the next utterance (docs/reports/voice-rca.md:
     * it used to end unresolved after the usual wait and its late answer was dropped).
     */
    @Test
    void aServiceThatAnswersEveryFlush_keepsItsLateAnswerOutOfTheNextUtterance() throws Exception {
        SpeechStream sarvam = (SpeechStream) ReflectionTestUtils.getField(handler(), "speech");
        ReflectionTestUtils.setField(handler(), "speech", answeringEveryFlush(sarvam));
        try {
            Browser b = connect("small1-d");
            Upstream u = attachUpstream(b);
            u.transcript("paanch maggi");                             // interim words of utterance 1
            Thread.sleep(50);
            fromBrowser(b, "{\"type\":\"flush\"}");                   // its answer is slow
            waitFor(b, "result", 3000);
            assertThat(b.ofType("result")).as("still waited for, past the usual wait").isEmpty();
            fromBrowser(b, "{\"type\":\"flush\"}");                   // utterance 2 ends
            Thread.sleep(100);
            u.transcript("paanch maggi");                             // utterance 1's answer, late
            u.transcript("do chini");                                 // utterance 2's answer
            waitForCount(b, "result", 2, 3000);
            Thread.sleep(300);

            say("answers every flush: " + b.received());
            List<JsonNode> results = b.ofType("result");
            assertSoftly(s -> {
                s.assertThat(results).hasSize(2);
                if (results.size() == 2) {
                    s.assertThat(results.get(0).path("utterance").asInt()).isEqualTo(1);
                    s.assertThat(results.get(0).path("unresolved").asBoolean()).as("utterance 1's late answer came").isFalse();
                    s.assertThat(results.get(0).path("text").asString()).isEqualTo("paanch maggi");
                    s.assertThat(results.get(1).path("utterance").asInt()).isEqualTo(2);
                    s.assertThat(results.get(1).path("text").asString()).as("utterance 2's words only").isEqualTo("do chini");
                }
                s.assertThat(b.types()).as("the page was told it's still hearing").contains("hearing#1");
                s.assertThat(b.ofType("late_transcript")).as("nothing dropped as late").isEmpty();
            });
        } finally {
            ReflectionTestUtils.setField(handler(), "speech", sarvam);
        }
    }

    /** Sarvam's stream, except that it answers every flush (as OpenAI's does). */
    private static SpeechStream answeringEveryFlush(SpeechStream s) {
        return new SpeechStream() {
            @Override public String name() { return s.name(); }
            @Override public boolean configured() { return s.configured(); }
            @Override public URI url() { return s.url(); }
            @Override public Map<String, String> headers() { return s.headers(); }
            @Override public long answerWaitMs(boolean heard) { return s.answerWaitMs(heard); }
            @Override public boolean answersEveryFlush() { return true; }
            @Override public Link open() { return s.open(); }
        };
    }
}
