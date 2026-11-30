package com.server.astra;

import com.server.ai.AiUsage;
import com.server.ai.SarvamSpeechStream;
import com.server.ai.VisionModel;
import com.server.handler.VoiceStreamHandler;
import com.server.service.DuesPhotoReader;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.util.AopTestUtils;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.WebSocketSession;

import java.lang.reflect.Field;
import java.net.http.HttpClient;
import java.net.http.HttpResponse;
import java.net.http.WebSocket;
import java.net.http.WebSocketHandshakeException;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;

/**
 * Security review 30 Oct 2026, AI and voice:
 * <ul>
 *   <li>S-H8: voice sockets open at once are limited (everyone's, and each person's): past that the
 *       socket isn't opened, with plain words why (close 1013, try again later);</li>
 *   <li>S-M16: paid readings running at once (bill photos, voice clips, dues photos) are limited:
 *       one with no free place never reaches the provider, and the person is told;</li>
 *   <li>S-L10: what a socket queues for a stalled speech service is held to MAX_QUEUED_CHARS,
 *       and stops counting in everyone's total once the browser has gone;</li>
 *   <li>S-L22 (voice): a failed handshake's answer from the provider stays in the log.</li>
 * </ul>
 * No firm has a limit of its own (owner, 31 Oct 2026). The limits are lowered on the AiUsage bean
 * for each test and put back after it.
 */
class AiLimitsTest extends R2TestBase {

    @Autowired private AiUsage usageBean;
    @Autowired private DuesPhotoReader duesReader;
    @Autowired private SarvamSpeechStream sarvamSpeech;

    private AiUsage usage;
    private final Map<String, Object> limits = new java.util.HashMap<>();

    @BeforeEach
    void keepTheLimits() {
        usage = AopTestUtils.getUltimateTargetObject(usageBean);
        for (String f : new String[]{"voicePerUser", "running", "slotWaitMs"}) {
            limits.put(f, ReflectionTestUtils.getField(usage, f));
        }
    }

    @AfterEach
    void putTheLimitsBack() {
        limits.forEach((f, v) -> ReflectionTestUtils.setField(usage, f, v));
    }

    /** Every place for a paid reading is taken, and a reading waits for one only briefly. */
    private void noFreePlace() {
        ReflectionTestUtils.setField(usage, "running", new java.util.concurrent.Semaphore(0));
        ReflectionTestUtils.setField(usage, "slotWaitMs", 50L);
    }

    private static String audio(int chars) {
        return "{\"audio\":{\"data\":\"" + "A".repeat(chars) + "\",\"sample_rate\":16000}}";
    }

    @Test
    void voiceSocketsAtOnce_perPerson_areLimited_andAClosedOneFreesItsPlace() throws Exception {
        ReflectionTestUtils.setField(usage, "voicePerUser", 1);
        Browser first = connect("limits-one");

        WebSocketSession second = browserSession("limits-two");
        handler().afterConnectionEstablished(second);
        verify(second).close(argThat((CloseStatus s) -> s.getCode() == CloseStatus.SERVICE_OVERLOAD.getCode()
                && s.getReason().startsWith("Voice is already on in another tab")));

        handler().afterConnectionClosed(first.session(), CloseStatus.NORMAL);
        connect("limits-three"); // its place is free again (connect checks it isn't closed)
    }

    @Test
    void noFreePlace_billPhotoAndVoiceClip_are429WithPlainWords_andNeverReachTheProvider() throws Exception {
        noFreePlace();
        byte[] jpeg = {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, 1};

        MvcResult photo = upload(owner, firmA, "/api/v1/bills/parse-image", "bill.jpg", "image/jpeg", jpeg);
        assertStatus(photo, 429);
        assertThat(body(photo).path("error").asString()).isEqualTo(AiUsage.CALLS_BUSY);

        MvcResult clip = mvc.perform(multipart("/api/v1/voice/transcribe-and-parse")
                .file(new MockMultipartFile("audio", "clip.webm", "audio/webm", new byte[]{0x1A, 0x45, (byte) 0xDF, (byte) 0xA3, 1}))
                .cookie(cookie(owner)).header("X-Shop-Id", firmA.getId())).andReturn();
        assertStatus(clip, 429);
        assertThat(body(clip).path("error").asString()).isEqualTo(AiUsage.CALLS_BUSY);
    }

    @Test
    void noFreePlace_duesPhotoSaysSoForThePhoto_andTheModelIsNeverAsked() throws Exception {
        DuesPhotoReader reader = AopTestUtils.getUltimateTargetObject(duesReader);
        Object realVision = ReflectionTestUtils.getField(reader, "vision");
        VisionModel vision = mock(VisionModel.class);
        when(vision.configured()).thenReturn(true);
        try {
            ReflectionTestUtils.setField(reader, "vision", vision);
            noFreePlace();
            MvcResult r = mvc.perform(multipart("/api/v1/customers/opening-dues/read")
                    .file(new MockMultipartFile("photos", "page.jpg", "image/jpeg", new byte[]{(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, 1}))
                    .cookie(cookie(owner)).header("X-Shop-Id", firmA.getId())).andReturn();
            assertStatus(r, 200);
            assertThat(body(r).path("photos").get(0).path("error").asString()).isEqualTo(AiUsage.CALLS_BUSY);
            assertThat(body(r).path("lines")).isEmpty();
            verify(vision, never()).read(any(), anyString(), anyString(), anyString(), anyInt(), any());
        } finally {
            ReflectionTestUtils.setField(reader, "vision", realVision);
        }
    }

    @Test
    void aStalledSpeechService_holdsAtMostMaxQueuedChars_andTheyStopCountingOnceTheBrowserHasGone() throws Exception {
        int cap = (int) ReflectionTestUtils.getField(VoiceStreamHandler.class, "MAX_QUEUED_CHARS");
        AtomicLong all = (AtomicLong) ReflectionTestUtils.getField(handler(), "queuedChars");
        long before = all.get();
        Browser b = connect("limits-queue");
        WebSocket ws = mock(WebSocket.class);
        when(ws.sendText(any(), anyBoolean())).thenReturn(new CompletableFuture<>()); // never sent
        when(ws.sendClose(anyInt(), anyString())).thenReturn(CompletableFuture.completedFuture(ws));
        sarvamConnections().put(b.session().getId(), ws);
        b.received().clear();

        for (int i = 0; i < 40; i++) fromBrowser(b, audio(60_000)); // 40 x 60 KB, under MAX_QUEUED_SENDS messages

        Object uplink = ((Map<?, ?>) ReflectionTestUtils.getField(handler(), "uplinks")).get(b.session().getId());
        long queued;
        synchronized (uplink) {
            queued = (long) ReflectionTestUtils.getField(uplink, "queuedChars");
        }
        assertThat(queued).isPositive().isLessThanOrEqualTo(cap);
        assertThat(all.get() - before).isEqualTo(queued);
        assertThat(b.ofType("error")).as("the browser is told once that audio was lost").hasSize(1);

        handler().afterConnectionClosed(b.session(), CloseStatus.NORMAL);
        assertThat(all.get()).as("a gone socket's queue no longer counts").isEqualTo(before);
    }

    @Test
    void aFailedHandshake_tellsTheBrowserPlainly_neverWhatTheProviderAnswered() throws Exception {
        HttpResponse<?> answer = mock(HttpResponse.class);
        when(answer.statusCode()).thenReturn(403);
        doReturn("{\"error\":{\"message\":\"Invalid API key sk-live-123\"}}").when(answer).body();
        HttpClient client = mock(HttpClient.class);
        WebSocket.Builder builder = mock(WebSocket.Builder.class);
        when(client.newWebSocketBuilder()).thenReturn(builder);
        when(builder.header(anyString(), anyString())).thenReturn(builder);
        when(builder.buildAsync(any(), any())).thenReturn(CompletableFuture.failedFuture(new WebSocketHandshakeException(answer)));

        Object oldKey = ReflectionTestUtils.getField(sarvamSpeech, "apiKey");
        Object oldClient = ReflectionTestUtils.getField(handler(), "upstreamClient");
        Browser b;
        try {
            ReflectionTestUtils.setField(handler(), "upstreamClient", client);
            ReflectionTestUtils.setField(sarvamSpeech, "apiKey", "limits-test-key-0000");
            b = connect("limits-handshake");
        } finally {
            ReflectionTestUtils.setField(handler(), "upstreamClient", oldClient);
            ReflectionTestUtils.setField(sarvamSpeech, "apiKey", oldKey);
        }

        assertThat(b.ofType("error")).singleElement().satisfies(m -> {
            assertThat(m.path("message").asString()).isEqualTo("Couldn't reach the speech service. Please try again in a minute.");
            assertThat(m.toString()).doesNotContain("403", "Invalid API key", "sk-live");
        });
    }

    @SuppressWarnings("unchecked")
    private Map<String, WebSocket> sarvamConnections() throws Exception {
        Field f = VoiceStreamHandler.class.getDeclaredField("sarvamConnections");
        f.setAccessible(true);
        return (Map<String, WebSocket>) f.get(handler());
    }
}
