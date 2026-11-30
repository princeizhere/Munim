package com.server.astra4;

import tools.jackson.databind.JsonNode;
import com.server.ai.OpenAiClient;
import com.server.ai.OpenAiSpeechStream;
import com.server.ai.SpeechStream;
import com.server.handler.VoiceStreamHandler;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.util.AopTestUtils;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;

import java.lang.management.ManagementFactory;
import java.net.URI;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/**
 * A4-1 (high): an audio frame on the voice socket names its own {@code sample_rate}, and with
 * AI_PROVIDER=openai the server resamples it to 24 kHz before anything else, allocating
 * {@code 24000 / rate} output samples per input sample. A rate of 1 turns one 64 KB message into a
 * ~1.15 GB array and ~576 million loop steps.
 * <p>
 * Safe here: only tiny frames (10–40 samples) are sent; the full-size figure is computed with the
 * code's own formula, never allocated.
 * <p>
 * Correct behaviour: a frame with an absurd rate is dropped (or its output is bounded): a frame
 * never comes out more than 3x its size (8 kHz, the lowest real microphone rate, to 24 kHz), and
 * handling an 80-byte frame never allocates megabytes. Run with app.ai.provider=openai and NO
 * OpenAI key, as the finding says.
 */
@TestPropertySource(properties = {
        "app.ai.provider=openai",
        "openai.api.key=",
        "openai.base-url=http://127.0.0.1:9/v1"
})
class A4F1SampleRateTest extends A4TestBase {

    @Autowired private VoiceStreamHandler handlerBean;
    @Autowired private SpeechStream speech;

    private final List<WebSocketSession> opened = new ArrayList<>();

    private static String frame(int decodedBytes, int rate) {
        byte[] pcm = new byte[decodedBytes];
        for (int i = 0; i < pcm.length; i++) pcm[i] = (byte) (i * 37);
        return "{\"audio\":{\"data\":\"" + Base64.getEncoder().encodeToString(pcm) + "\",\"sample_rate\":" + rate + "}}";
    }

    /** Bytes of PCM the link would send upstream for this frame (0 when it drops it). */
    private int outBytes(SpeechStream.Link link, String frame) throws Exception {
        String out = link.audio(frame);
        if (out == null) return 0;
        JsonNode msg = json.readTree(out);
        return Base64.getDecoder().decode(msg.path("audio").asString()).length;
    }

    /** The size of the short[] the resampler would allocate, by the code's own formula (OpenAiSpeechStream:330). */
    private static long plannedOutBytes(int decodedBytes, int rate) {
        int n = decodedBytes / 2;
        double step = (double) rate / 24000;
        return 2L * ((long) Math.ceil((n + 1) / step) + 1);
    }

    @Test
    void a4_1_link_resample_isBoundedForAnAbsurdRate() throws Exception {
        // No key at all: the link is still made and still resamples.
        OpenAiSpeechStream noKey = new OpenAiSpeechStream(new OpenAiClient("", "http://127.0.0.1:9/v1", "none"),
                "gpt-live-transcribe", "hi,en", 3000);
        log("A4-1", "OpenAI configured (key present) = " + noKey.configured());

        int normalIn = 3200; // 100 ms of 16 kHz mono 16-bit
        int normalOut = outBytes(noKey.open(), frame(normalIn, 16000));
        log("A4-1", "normal frame: " + normalIn + " B at 16000 Hz -> " + normalOut + " B (x"
                + String.format("%.2f", normalOut / (double) normalIn) + ")");

        boolean bounded = true;
        for (int in : new int[]{20, 40, 80}) {
            long t0 = System.nanoTime();
            int out = outBytes(noKey.open(), frame(in, 1));
            long ms = (System.nanoTime() - t0) / 1_000_000;
            log("A4-1", "attack frame: " + in + " B at sample_rate=1 -> " + out + " B upstream (x" + (out / in) + ", "
                    + ms + " ms)");
            if (out > 3 * in + 64) bounded = false;
        }
        int maxFrameBytes = 48_000; // 64,000 base64 chars, under the socket's 65,536-char limit
        long planned = plannedOutBytes(maxFrameBytes, 1);
        log("A4-1", "one max-size frame (" + maxFrameBytes + " B decoded) at sample_rate=1 would allocate a short[] of "
                + planned + " bytes, then the same again as byte[] and ~4/3 of that as base64 (NOT run)");
        log("A4-1", "loop steps for that frame ~= " + (planned / 2));

        assertThat(bounded).as("a frame at sample_rate=1 must be dropped or bounded to <= 3x its size").isTrue();
    }

    @Test
    void a4_1_cashier_overVoiceSocket_withNoKey_smallFrameDoesNotAllocateMegabytes() throws Exception {
        log("A4-1", "speech service = " + speech.name() + ", configured = " + speech.configured());
        VoiceStreamHandler handler = AopTestUtils.getUltimateTargetObject(handlerBean);
        WebSocketSession s = cashierSocket();
        List<String> toBrowser = new CopyOnWriteArrayList<>();
        doAnswer(inv -> {
            toBrowser.add(((TextMessage) inv.getArgument(0)).getPayload());
            return null;
        }).when(s).sendMessage(any());
        handler.afterConnectionEstablished(s);
        opened.add(s);
        verify(s, never()).close(any());
        log("A4-1", "cashier socket accepted; told the browser: " + toBrowser);

        com.sun.management.ThreadMXBean mx = (com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean();
        // Warm up both paths so class loading isn't counted.
        handler.handleMessage(s, new TextMessage(frame(80, 16000)));
        handler.handleMessage(s, new TextMessage(frame(20, 1)));

        long normal = allocated(mx, handler, s, frame(80, 16000));
        log("A4-1", "80 B frame at 16000 Hz: handler allocated " + normal + " B");
        long worst = 0;
        for (int in : new int[]{20, 40, 80}) {
            long a = allocated(mx, handler, s, frame(in, 1));
            worst = Math.max(worst, a);
            log("A4-1", in + " B frame at sample_rate=1: handler allocated " + a + " B (x" + (a / in) + " of the frame)");
        }
        verify(s, never()).close(any());
        assertThat(worst).as("handling an 80-byte audio frame must not allocate megabytes").isLessThan(256 * 1024);
    }

    private long allocated(com.sun.management.ThreadMXBean mx, VoiceStreamHandler h, WebSocketSession s, String frame)
            throws Exception {
        long before = mx.getCurrentThreadAllocatedBytes();
        h.handleMessage(s, new TextMessage(frame));
        return mx.getCurrentThreadAllocatedBytes() - before;
    }

    private WebSocketSession cashierSocket() {
        WebSocketSession s = mock(WebSocketSession.class);
        when(s.getId()).thenReturn("a4f1-" + run + "-" + seq());
        when(s.getUri()).thenReturn(URI.create("ws://localhost/ws/voice?shopId=" + firmA.getId()));
        HttpHeaders h = new HttpHeaders();
        h.add(HttpHeaders.COOKIE, "jwt=" + cookie(cashier).getValue());
        h.add(HttpHeaders.HOST, "localhost");
        when(s.getHandshakeHeaders()).thenReturn(h);
        when(s.isOpen()).thenReturn(true);
        return s;
    }

    @AfterEach
    void closeSockets() throws Exception {
        VoiceStreamHandler handler = AopTestUtils.getUltimateTargetObject(handlerBean);
        for (WebSocketSession s : opened) handler.afterConnectionClosed(s, CloseStatus.NORMAL);
        opened.clear();
    }
}
