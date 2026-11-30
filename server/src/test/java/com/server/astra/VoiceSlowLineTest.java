package com.server.astra;

import com.server.ai.OpenAiClient;
import com.server.ai.OpenAiSpeechStream;
import com.server.ai.SarvamSpeechStream;
import com.server.handler.VoiceStreamHandler;
import tools.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.socket.BinaryMessage;
import org.springframework.web.socket.WebSocketSession;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.math.BigDecimal;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Voice on a slow line (docs/reports/voice-rca.md, weak points 1-3), with a fake speech service:
 * audio sent while the speech service connects is held and sent in order (binary or text alike,
 * within the hold's cap); binary PCM is taken as audio; and a transcript later than the usual
 * wait, while the line is slow, is still delivered, once, in utterance order.
 */
class VoiceSlowLineTest extends R2TestBase {

    @Autowired private SarvamSpeechStream sarvamSpeech;

    private static byte[] pcm(int n, int fill) {
        byte[] b = new byte[n];
        java.util.Arrays.fill(b, (byte) fill);
        return b;
    }

    private void binary(Browser b, byte[] pcm) throws Exception {
        handler().handleMessage(b.session(), new BinaryMessage(pcm));
    }

    private static String b64(byte[] pcm) {
        return Base64.getEncoder().encodeToString(pcm);
    }

    /** Connects a browser whose speech-service handshake waits until the test completes {@code handshake}. */
    private Browser connectSlowHandshake(String tag, CompletableFuture<WebSocket> handshake) throws Exception {
        HttpClient client = mock(HttpClient.class);
        WebSocket.Builder builder = mock(WebSocket.Builder.class);
        when(client.newWebSocketBuilder()).thenReturn(builder);
        when(builder.header(anyString(), anyString())).thenReturn(builder);
        when(builder.buildAsync(any(), any())).thenReturn(handshake);
        Object oldKey = ReflectionTestUtils.getField(sarvamSpeech, "apiKey");
        Object oldClient = ReflectionTestUtils.getField(handler(), "upstreamClient");
        try {
            ReflectionTestUtils.setField(handler(), "upstreamClient", client);
            ReflectionTestUtils.setField(sarvamSpeech, "apiKey", "slow-line-test-key");
            return connect(tag);
        } finally {
            ReflectionTestUtils.setField(handler(), "upstreamClient", oldClient);
            ReflectionTestUtils.setField(sarvamSpeech, "apiKey", oldKey);
        }
    }

    @Test
    void binaryAndTextAudioSentWhileConnectingGoOutInOrderOnceConnected() throws Exception {
        CompletableFuture<WebSocket> handshake = new CompletableFuture<>();
        Browser b = connectSlowHandshake("slow-1", handshake);

        byte[] one = pcm(8192, 1), two = pcm(8192, 2), four = pcm(4096, 4);
        binary(b, one);                                                                  // said from the first tap
        fromBrowser(b, "{\"audio\":{\"data\":\"TEXT3\",\"encoding\":\"audio/wav\",\"sample_rate\":16000}}");
        binary(b, two);
        fromBrowser(b, "{\"type\":\"flush\"}");                                          // a pause before it's connected

        List<String> sent = new CopyOnWriteArrayList<>();
        handshake.complete(fakeUpstreamSocket(sent));
        binary(b, four);

        List<String> order = new ArrayList<>();
        for (String m : sent) {
            if (m.contains(b64(one))) order.add("one");
            else if (m.contains("TEXT3")) order.add("text");
            else if (m.contains(b64(two))) order.add("two");
            else if (m.contains(b64(four))) order.add("four");
            else if (m.contains("flush")) order.add("flush");
        }
        assertThat(order).containsExactly("one", "text", "two", "flush", "four");
        assertThat(sent.get(0)).contains("\"sample_rate\":16000");
        assertThat(b.types()).contains("connected#");
    }

    @Test
    void theHoldWhileConnectingIsStillCapped() throws Exception {
        CompletableFuture<WebSocket> handshake = new CompletableFuture<>();
        Browser b = connectSlowHandshake("slow-2", handshake);

        // 40 binary frames of 8 KB (about 10 s of audio): more than the hold takes (about 6 s).
        for (int i = 0; i < 40; i++) binary(b, pcm(8192, i));
        List<String> sent = new CopyOnWriteArrayList<>();
        handshake.complete(fakeUpstreamSocket(sent));

        assertThat(sent.size()).as("held frames sent").isBetween(1, 39);
        for (int i = 0; i < sent.size(); i++) {
            assertThat(sent.get(i)).as("frame %d in order", i).contains(b64(pcm(8192, i)));
        }
        assertThat(b.ofType("error")).as("the browser is told audio was lost").hasSize(1);
    }

    @Test
    void malformedBinaryAudioIsDropped() throws Exception {
        assertThat(VoiceStreamHandler.binaryAudio(java.nio.ByteBuffer.wrap(new byte[0]))).isNull();
        assertThat(VoiceStreamHandler.binaryAudio(java.nio.ByteBuffer.wrap(new byte[3]))).isNull();
        assertThat(VoiceStreamHandler.binaryAudio(java.nio.ByteBuffer.wrap(new byte[VoiceStreamHandler.MAX_BINARY_BYTES + 2]))).isNull();
        String ok = VoiceStreamHandler.binaryAudio(java.nio.ByteBuffer.wrap(pcm(4, 7)));
        assertThat(ok).isEqualTo("{\"audio\":{\"data\":\"" + b64(pcm(4, 7)) + "\",\"encoding\":\"audio/wav\",\"sample_rate\":16000}}");

        Browser b = connect("slow-3");
        Upstream u = attachUpstream(b);
        binary(b, new byte[3]);                     // odd: not 16-bit PCM
        binary(b, pcm(8192, 9));
        assertThat(u.sent()).hasSize(1);
        assertThat(u.sent().get(0)).contains(b64(pcm(8192, 9)));
    }

    /** A fake speech service whose sends stay unfinished while {@code slow} (a full upload). */
    private record SlowUpstream(Upstream up, AtomicBoolean slow, List<CompletableFuture<WebSocket>> waiting) {
        void catchUp() {
            slow.set(false);
            for (CompletableFuture<WebSocket> f : List.copyOf(waiting)) f.complete(up.ws());
        }
    }

    @SuppressWarnings("unchecked")
    private SlowUpstream attachSlowUpstream(Browser b) throws Exception {
        VoiceStreamHandler h = handler();
        List<String> sent = new CopyOnWriteArrayList<>();
        AtomicBoolean slow = new AtomicBoolean(true);
        List<CompletableFuture<WebSocket>> waiting = new CopyOnWriteArrayList<>();
        WebSocket ws = mock(WebSocket.class);
        AtomicReference<WebSocket> self = new AtomicReference<>(ws);
        when(ws.sendText(any(), anyBoolean())).thenAnswer(inv -> {
            sent.add(inv.getArgument(0).toString());
            if (!slow.get()) return CompletableFuture.completedFuture(self.get());
            CompletableFuture<WebSocket> f = new CompletableFuture<>();
            waiting.add(f);
            return f;
        });
        when(ws.sendClose(anyInt(), anyString())).thenReturn(CompletableFuture.completedFuture(ws));
        Field conns = VoiceStreamHandler.class.getDeclaredField("sarvamConnections");
        conns.setAccessible(true);
        ((Map<String, WebSocket>) conns.get(h)).put(b.session().getId(), ws);
        Class<?> listenerClass = Class.forName(VoiceStreamHandler.class.getName() + "$SarvamListener");
        Constructor<?> c = listenerClass.getDeclaredConstructor(VoiceStreamHandler.class, WebSocketSession.class);
        c.setAccessible(true);
        b.received().clear();
        return new SlowUpstream(new Upstream(ws, (WebSocket.Listener) c.newInstance(h, b.session()), sent), slow, waiting);
    }

    @Test
    void aLateTranscriptOnASlowLineIsDeliveredOnceAndInOrder() throws Exception {
        product(firmA, "Maggi Masala", new BigDecimal("12"), 100);
        Browser b = connect("slow-4");
        SlowUpstream s = attachSlowUpstream(b);
        Upstream u = s.up();

        fromBrowser(b, "{\"audio\":{\"data\":\"AAAA\",\"encoding\":\"audio/wav\",\"sample_rate\":16000}}"); // "paanch maggi"
        u.speech();
        fromBrowser(b, "{\"type\":\"flush\"}");                                                             // utterance 1 ends
        fromBrowser(b, "{\"audio\":{\"data\":\"BBBB\",\"encoding\":\"audio/wav\",\"sample_rate\":16000}}"); // "do maggi"
        u.speech();
        fromBrowser(b, "{\"type\":\"flush\"}");                                                             // utterance 2 ends

        // Past the old 2 s wait: nothing is given up, the page is told it's still being heard.
        Thread.sleep(VoiceStreamHandler.FLUSH_ANSWER_WAIT_MS + 700);
        assertThat(b.types()).contains("hearing#1");
        assertThat(b.ofType("utterance_end")).isEmpty();
        assertThat(b.ofType("result")).isEmpty();

        // The line catches up and the answers come, late, in flush order.
        s.catchUp();
        u.transcript("paanch maggi");
        u.transcript("do maggi");
        waitForCount(b, "result", 2, 8000);
        Thread.sleep(300); // anything doubled would be out by now

        List<JsonNode> results = b.ofType("result");
        assertThat(results).extracting(m -> m.path("utterance").asInt()).containsExactly(1, 2);
        assertThat(results).extracting(m -> m.path("text").asString()).containsExactly("paanch maggi", "do maggi");
        assertThat(results).allSatisfy(m -> assertThat(m.has("unresolved")).isFalse());
        assertThat(b.ofType("late_transcript")).isEmpty();
        assertThat(b.ofType("utterance_end")).isEmpty();
    }

    @Test
    void aFlushSarvamHadNoAudioForYetIsNotTakenForSilenceOnASlowLine() throws Exception {
        product(firmA, "Maggi Masala", new BigDecimal("12"), 100);
        Browser b = connect("slow-7");
        SlowUpstream s = attachSlowUpstream(b);
        Upstream u = s.up();

        // The audio is still queued, so Sarvam hasn't signalled speech when the flush comes.
        fromBrowser(b, "{\"audio\":{\"data\":\"AAAA\",\"encoding\":\"audio/wav\",\"sample_rate\":16000}}");
        fromBrowser(b, "{\"type\":\"flush\"}");
        Thread.sleep(VoiceStreamHandler.FLUSH_ANSWER_WAIT_MS + 700);
        assertThat(b.types()).contains("hearing#1");
        assertThat(b.ofType("utterance_end")).as("not ended empty as a cough would be").isEmpty();

        s.catchUp();
        u.speech();
        u.transcript("paanch maggi");
        waitFor(b, "result", 8000);
        Thread.sleep(300);
        assertThat(b.ofType("result")).hasSize(1);
        assertThat(b.ofType("result").get(0).path("utterance").asInt()).isEqualTo(1);
        assertThat(b.ofType("result").get(0).path("text").asString()).isEqualTo("paanch maggi");
        assertThat(b.ofType("late_transcript")).isEmpty();
    }

    @Test
    void onAFastLineAnUnansweredFlushStillEndsAfterTheUsualWait() throws Exception {
        Browser b = connect("slow-5");
        Upstream u = attachUpstream(b); // every send finishes at once
        fromBrowser(b, "{\"audio\":{\"data\":\"AAAA\",\"encoding\":\"audio/wav\",\"sample_rate\":16000}}");
        u.speech();
        fromBrowser(b, "{\"type\":\"flush\"}");
        waitFor(b, "utterance_end", VoiceStreamHandler.FLUSH_ANSWER_WAIT_MS + 2000);
        assertThat(b.ofType("utterance_end")).hasSize(1);
        assertThat(b.ofType("utterance_end").get(0).path("unresolved").asBoolean()).isTrue();
        assertThat(b.types()).doesNotContain("hearing#1");
    }

    @Test
    void openAiIsWaitedForPastItsUsualWaitAndAnsweredOnce() throws Exception {
        product(firmA, "Maggi Masala", new BigDecimal("12"), 100);
        // The voice job on OpenAI, with a short usual wait; its handshake never finishes (no real
        // service is called) and a fake connection is put in place instead.
        OpenAiSpeechStream openAi = new OpenAiSpeechStream(
                new OpenAiClient("test-only-key-0000", "http://127.0.0.1:9/v1", "none"), "m", "hi,en", 300);
        Object oldSpeech = ReflectionTestUtils.getField(handler(), "speech");
        Object oldClient = ReflectionTestUtils.getField(handler(), "upstreamClient");
        HttpClient client = mock(HttpClient.class);
        WebSocket.Builder builder = mock(WebSocket.Builder.class);
        when(client.newWebSocketBuilder()).thenReturn(builder);
        when(builder.header(anyString(), anyString())).thenReturn(builder);
        when(builder.buildAsync(any(), any())).thenReturn(new CompletableFuture<>());
        try {
            ReflectionTestUtils.setField(handler(), "speech", openAi);
            ReflectionTestUtils.setField(handler(), "upstreamClient", client);
            Browser b = connect("slow-6");
            Upstream u = attachUpstream(b);

            binary(b, pcm(3200, 0));                                     // "paanch maggi", as raw PCM
            fromBrowser(b, "{\"type\":\"flush\"}");
            assertThat(u.sent()).anySatisfy(m -> assertThat(m).contains("input_audio_buffer.append"));
            assertThat(u.sent()).anySatisfy(m -> assertThat(m).contains("input_audio_buffer.commit"));

            Thread.sleep(1500);                                          // five times its usual wait
            assertThat(b.types()).contains("hearing#1");
            assertThat(b.ofType("utterance_end")).isEmpty();

            u.listener().onText(u.ws(), "{\"type\":\"input_audio_buffer.committed\",\"item_id\":\"item1\"}", true);
            u.listener().onText(u.ws(), "{\"type\":\"conversation.item.input_audio_transcription.completed\","
                    + "\"item_id\":\"item1\",\"transcript\":\"paanch maggi\"}", true);
            waitFor(b, "result", 8000);
            Thread.sleep(300);

            assertThat(b.ofType("result")).hasSize(1);
            assertThat(b.ofType("result").get(0).path("utterance").asInt()).isEqualTo(1);
            assertThat(b.ofType("result").get(0).has("unresolved")).isFalse();
            assertThat(b.ofType("late_transcript")).isEmpty();
        } finally {
            ReflectionTestUtils.setField(handler(), "speech", oldSpeech);
            ReflectionTestUtils.setField(handler(), "upstreamClient", oldClient);
        }
    }
}
