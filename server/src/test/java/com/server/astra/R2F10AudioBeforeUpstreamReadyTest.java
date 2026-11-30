package com.server.astra;

import com.server.ai.SarvamSpeechStream;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.util.ReflectionTestUtils;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

/**
 * R2-10 (server half): VoiceStreamHandler.connectToSarvam (lines 240-259) opens the speech-service
 * socket asynchronously and only puts it in sarvamConnections when the handshake completes. Until
 * then handleTextMessage (lines 297-298) logs "No Sarvam connection" and drops the audio; nothing
 * buffers it.
 * <p>
 * The handshake is faked: the handler's HttpClient is a mock (put in for the connect only) so
 * buildAsync returns a future the test completes later, as a slow handshake would. A Sarvam key is
 * set on the handler for the duration of the test.
 * <p>
 * Correct behaviour: audio the browser sends before the handshake finishes reaches the speech service
 * (buffered and sent, in order) once it is connected.
 */
class R2F10AudioBeforeUpstreamReadyTest extends R2TestBase {

    /** Holds the Sarvam key the handler connects with (app.ai.provider is sarvam in tests). */
    @Autowired private SarvamSpeechStream sarvamSpeech;

    private static String audio(String data) {
        return "{\"audio\":{\"data\":\"" + data + "\",\"encoding\":\"audio/wav\",\"sample_rate\":16000}}";
    }

    @Test
    void audioSentDuringTheUpstreamHandshakeIsNotLost() throws Exception {
        CompletableFuture<WebSocket> handshake = new CompletableFuture<>();
        AtomicReference<WebSocket.Listener> listener = new AtomicReference<>();
        AtomicReference<URI> dialled = new AtomicReference<>();
        HttpClient client = mock(HttpClient.class);
        WebSocket.Builder builder = mock(WebSocket.Builder.class);
        when(client.newWebSocketBuilder()).thenReturn(builder);
        when(builder.header(anyString(), anyString())).thenReturn(builder);
        when(builder.buildAsync(any(), any())).thenAnswer(inv -> {
            dialled.set(inv.getArgument(0));
            listener.set(inv.getArgument(1));
            return handshake;                                     // still connecting
        });

        Object oldKey = ReflectionTestUtils.getField(sarvamSpeech, "apiKey");
        Object oldClient = ReflectionTestUtils.getField(handler(), "upstreamClient");
        Browser b;
        try {
            ReflectionTestUtils.setField(handler(), "upstreamClient", client);
            ReflectionTestUtils.setField(sarvamSpeech, "apiKey", "r2-test-key-0000");
            b = connect("r2-10");                                 // browser socket open; upstream handshake starts
        } finally {
            ReflectionTestUtils.setField(handler(), "upstreamClient", oldClient);
            ReflectionTestUtils.setField(sarvamSpeech, "apiKey", oldKey);
        }
        assertThat(listener.get()).as("the handler started an upstream handshake").isNotNull();

        // The user starts speaking at once.
        fromBrowser(b, audio("CHUNK1"));
        fromBrowser(b, audio("CHUNK2"));
        List<String> beforeReady = List.copyOf(b.types());

        // The handshake completes (e.g. a second later).
        List<String> sent = new CopyOnWriteArrayList<>();
        WebSocket upstream = fakeUpstreamSocket(sent);
        handshake.complete(upstream);
        fromBrowser(b, audio("CHUNK3"));
        fromBrowser(b, "{\"type\":\"flush\"}");

        r2(10, "upstream dialled: " + dialled.get());
        r2(10, "browser messages before the handshake finished: " + beforeReady + "; after: " + b.types());
        r2(10, "audio the browser sent: CHUNK1, CHUNK2 (during the handshake), CHUNK3 (after), then flush");
        r2(10, "what reached the speech service: " + sent.stream()
                .map(m -> m.contains("CHUNK") ? m.replaceAll(".*(CHUNK\\d).*", "$1") : m).toList()
                + " | expected [CHUNK1, CHUNK2, CHUNK3, {\"type\":\"flush\"}]");

        assertThat(String.join(" ", sent)).as("audio sent before the upstream was ready")
                .contains("CHUNK1").contains("CHUNK2");
    }
}
