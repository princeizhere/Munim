package com.server.astra;

import com.server.ai.SarvamSpeechStream;
import com.server.handler.VoiceStreamHandler;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.util.ReflectionTestUtils;

import java.lang.reflect.Field;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.util.Collection;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.SoftAssertions.assertSoftly;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * S-5 (security review 25 Oct): VoiceStreamHandler decides a message is a flush only from the
 * client's {@code "type":"flush"} (line 425) and then keeps or queues the client's whole payload:
 * Uplink.hold skips the MAX_HELD_CHARS cap for flushes (line 208), and Uplink.send skips the
 * MAX_QUEUED_SENDS cap because flushes are sent as not droppable (lines 216, 436). Each flush also
 * makes a Closing (closeUtterance, lines 476-494).
 * <p>
 * Scaled down: a few hundred KB, a few hundred messages. The handshake is faked as in R2-10
 * (a mocked HttpClient in the handler; it never completes) to hold the socket in the "connecting"
 * state; a fake upstream whose sends never complete stands for a slow speech service.
 * Correct behaviour: a socket's held text and queued sends stay within the caps whatever the
 * message type, and a flush is forwarded as a small canonical message, not the client's payload.
 */
class SecF5VoiceFlushLimitsTest extends R2TestBase {

    /** Holds the Sarvam key the handler connects with (app.ai.provider is sarvam in tests). */
    @Autowired private SarvamSpeechStream sarvamSpeech;

    static void sec(String line) {
        System.out.println("[SEC S-5] " + line);
    }

    private static String padded(String type, int chars) {
        String pad = "A".repeat(chars);
        return "audio".equals(type)
                ? "{\"audio\":{\"data\":\"" + pad + "\",\"encoding\":\"audio/wav\",\"sample_rate\":16000}}"
                : "{\"type\":\"flush\",\"padding\":\"" + pad + "\"}";
    }

    private Object uplink(Browser b) throws Exception {
        Field f = VoiceStreamHandler.class.getDeclaredField("uplinks");
        f.setAccessible(true);
        return ((Map<?, ?>) f.get(handler())).get(b.session().getId());
    }

    private int heldChars(Browser b) throws Exception {
        Object up = uplink(b);
        synchronized (up) {
            return (int) ReflectionTestUtils.getField(up, "heldChars");
        }
    }

    private int heldMessages(Browser b) throws Exception {
        Object up = uplink(b);
        synchronized (up) {
            return ((Collection<?>) ReflectionTestUtils.getField(up, "held")).size();
        }
    }

    private int queued(Browser b) throws Exception {
        return ((AtomicInteger) ReflectionTestUtils.getField(uplink(b), "queued")).get();
    }

    private int unfinished(Browser b) throws Exception {
        Field f = VoiceStreamHandler.class.getDeclaredField("utterances");
        f.setAccessible(true);
        Object u = ((Map<?, ?>) f.get(handler())).get(b.session().getId());
        synchronized (u) {
            return ((Collection<?>) ReflectionTestUtils.getField(u, "unfinished")).size();
        }
    }

    /** Flushed utterances of this socket waiting for the speech service's answer (each with a timer). */
    private int awaiting(Browser b) throws Exception {
        Field f = VoiceStreamHandler.class.getDeclaredField("utterances");
        f.setAccessible(true);
        Object u = ((Map<?, ?>) f.get(handler())).get(b.session().getId());
        synchronized (u) {
            return ((Collection<?>) ReflectionTestUtils.getField(u, "awaiting")).size();
        }
    }

    /** A browser socket whose speech-service handshake never finishes (held in "connecting"). */
    private Browser connecting(String tag) throws Exception {
        HttpClient client = mock(HttpClient.class);
        WebSocket.Builder builder = mock(WebSocket.Builder.class);
        when(client.newWebSocketBuilder()).thenReturn(builder);
        when(builder.header(anyString(), anyString())).thenReturn(builder);
        when(builder.buildAsync(any(), any())).thenReturn(new CompletableFuture<>());
        Object oldKey = ReflectionTestUtils.getField(sarvamSpeech, "apiKey");
        Object oldClient = ReflectionTestUtils.getField(handler(), "upstreamClient");
        try {
            ReflectionTestUtils.setField(handler(), "upstreamClient", client);
            ReflectionTestUtils.setField(sarvamSpeech, "apiKey", "sec5-test-key-0000");
            return connect(tag);
        } finally {
            ReflectionTestUtils.setField(handler(), "upstreamClient", oldClient);
            ReflectionTestUtils.setField(sarvamSpeech, "apiKey", oldKey);
        }
    }

    @Test
    void heldTextStaysCappedForFlushesToo() throws Exception {
        int cap = (int) ReflectionTestUtils.getField(VoiceStreamHandler.class, "MAX_HELD_CHARS");
        int each = 64 * 1024;
        int count = 8; // 8 x 64 KB = 512 KB, twice the cap

        Browser audio = connecting("s5-audio");
        for (int i = 0; i < count; i++) fromBrowser(audio, padded("audio", each));
        Browser flush = connecting("s5-flush");
        for (int i = 0; i < count; i++) fromBrowser(flush, padded("flush", each));

        int audioHeld = heldChars(audio), flushHeld = heldChars(flush);
        sec("while the speech service connects (cap MAX_HELD_CHARS = " + cap + " chars):");
        sec("  " + count + " audio messages of " + each + " chars -> held " + audioHeld + " chars in "
                + heldMessages(audio) + " messages (capped)");
        sec("  " + count + " flush messages padded to " + each + " chars -> held " + flushHeld + " chars in "
                + heldMessages(flush) + " messages, " + unfinished(flush) + " open utterances");
        sec("  expected: flushes held within the cap too (or reduced to a small canonical flush)");

        assertSoftly(s -> {
            s.assertThat(audioHeld).as("audio held").isLessThanOrEqualTo(cap);
            s.assertThat(flushHeld).as("flush payload held while connecting").isLessThanOrEqualTo(cap);
        });
    }

    @Test
    void queuedSendsStayCappedForFlushesToo() throws Exception {
        int cap = (int) ReflectionTestUtils.getField(VoiceStreamHandler.class, "MAX_QUEUED_SENDS");
        int count = cap + 100;
        int each = 1024;

        Browser audio = connect("s5-q-audio");
        stalledUpstream(audio);
        for (int i = 0; i < count; i++) fromBrowser(audio, padded("audio", each));
        Browser flush = connect("s5-q-flush");
        AtomicInteger flushSent = stalledUpstream(flush);
        for (int i = 0; i < count; i++) fromBrowser(flush, padded("flush", each));

        int audioQueued = queued(audio), flushQueued = queued(flush);
        int timers = awaiting(flush);
        sec("connected to a stalled speech service (cap MAX_QUEUED_SENDS = " + cap + "):");
        sec("  " + count + " audio messages -> " + audioQueued + " queued (capped; the rest dropped)");
        sec("  " + count + " flush messages padded to " + each + " chars -> " + flushQueued + " queued, "
                + flushSent.get() + " handed to the upstream socket, ~" + (flushQueued * (long) each >> 10)
                + " KB of client padding retained, " + unfinished(flush) + " unfinished utterances, " + timers + " awaiting an answer with a timer each");
        sec("  expected: at most " + cap + " queued whatever the message type");

        assertSoftly(s -> {
            s.assertThat(audioQueued).as("audio queued").isLessThanOrEqualTo(cap);
            s.assertThat(flushQueued).as("flushes queued to a stalled upstream").isLessThanOrEqualTo(cap);
        });
    }

    /** Puts an upstream in place whose sends never complete (a stalled speech service). */
    @SuppressWarnings("unchecked")
    private AtomicInteger stalledUpstream(Browser b) throws Exception {
        AtomicInteger calls = new AtomicInteger();
        WebSocket ws = mock(WebSocket.class);
        when(ws.sendText(any(), anyBoolean())).thenAnswer(inv -> {
            calls.incrementAndGet();
            return new CompletableFuture<WebSocket>();
        });
        when(ws.sendClose(anyInt(), anyString())).thenReturn(CompletableFuture.completedFuture(ws));
        Field conns = VoiceStreamHandler.class.getDeclaredField("sarvamConnections");
        conns.setAccessible(true);
        ((Map<String, WebSocket>) conns.get(handler())).put(b.session().getId(), ws);
        return calls;
    }
}
