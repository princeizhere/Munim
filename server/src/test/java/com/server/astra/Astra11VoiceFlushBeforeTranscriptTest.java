package com.server.astra;

import tools.jackson.databind.JsonNode;
import com.server.handler.VoiceStreamHandler;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.test.util.AopTestUtils;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.math.BigDecimal;
import java.net.URI;
import java.net.http.WebSocket;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * AS-11: VoiceStreamHandler.handleTextMessage, on {"type":"flush"} (lines 213-238), forwards the
 * flush to the speech service and in the same call reads and clears the transcript buffer.
 * A transcript the speech service sends back FOR that flush lands later in
 * SarvamListener.handleSarvamMessage (lines 453-495), which only fills the buffer and runs the
 * name-only interimMatch (quantity 0); it never runs the final parse.
 * <p>
 * The speech service is faked: a mocked java.net.http.WebSocket is put in the handler's
 * sarvamConnections, and the handler's own SarvamListener is driven by the test. The browser is
 * a mocked WebSocketSession signed in as firm A's owner. With no Sarvam key the final parse
 * falls back to the regex parser, which reads "paanch maggi" as 5 x Maggi.
 * <p>
 * Correct behaviour: saying "paanch maggi" and pausing (silence flush) produces a final
 * "result" with 5 x Maggi, whether the transcript arrives just before or just after the flush.
 */
class Astra11VoiceFlushBeforeTranscriptTest extends AstraTestBase {

    @Autowired private VoiceStreamHandler handlerBean;

    private final List<WebSocketSession> opened = new ArrayList<>();

    private VoiceStreamHandler handler() {
        return AopTestUtils.getUltimateTargetObject(handlerBean);
    }

    /** The browser side: a signed-in socket for firm A whose outgoing messages are recorded. */
    private record Browser(WebSocketSession session, List<JsonNode> received) {
        List<String> types() {
            return received.stream().map(m -> m.path("type").asString()).toList();
        }

        List<JsonNode> ofType(String type) {
            return received.stream().filter(m -> type.equals(m.path("type").asString())).toList();
        }
    }

    /** The fake speech service: what the handler sent it, and the handler's listener for its replies. */
    private record Upstream(WebSocket ws, WebSocket.Listener listener, List<String> sent) {
        void transcript(String text) {
            listener.onText(ws, "{\"type\":\"data\",\"data\":{\"transcript\":\"" + text + "\"}}", true);
        }
    }

    private Browser connect() throws Exception {
        WebSocketSession s = mock(WebSocketSession.class);
        List<JsonNode> received = new CopyOnWriteArrayList<>();
        when(s.getId()).thenReturn("astra11-" + run + "-" + seq());
        when(s.getUri()).thenReturn(URI.create("ws://localhost/ws/voice?shopId=" + firmA.getId()));
        HttpHeaders h = new HttpHeaders();
        h.add(HttpHeaders.COOKIE, "jwt=" + cookie(owner).getValue());
        h.add(HttpHeaders.HOST, "localhost");
        when(s.getHandshakeHeaders()).thenReturn(h);
        when(s.isOpen()).thenReturn(true);
        doAnswer(inv -> {
            received.add(json.readTree(((TextMessage) inv.getArgument(0)).getPayload()));
            return null;
        }).when(s).sendMessage(any());
        handler().afterConnectionEstablished(s);
        opened.add(s);
        verify(s, never()).close(any());
        return new Browser(s, received);
    }

    @SuppressWarnings("unchecked")
    private Upstream attachUpstream(Browser b) throws Exception {
        VoiceStreamHandler h = handler();
        WebSocket ws = mock(WebSocket.class);
        List<String> sent = new CopyOnWriteArrayList<>();
        when(ws.sendText(any(), anyBoolean())).thenAnswer(inv -> {
            sent.add(inv.getArgument(0).toString());
            return CompletableFuture.completedFuture(ws);
        });
        when(ws.sendClose(anyInt(), anyString())).thenReturn(CompletableFuture.completedFuture(ws));
        Field conns = VoiceStreamHandler.class.getDeclaredField("sarvamConnections");
        conns.setAccessible(true);
        ((Map<String, WebSocket>) conns.get(h)).put(b.session().getId(), ws);
        Class<?> listenerClass = Class.forName(VoiceStreamHandler.class.getName() + "$SarvamListener");
        Constructor<?> c = listenerClass.getDeclaredConstructor(VoiceStreamHandler.class, WebSocketSession.class);
        c.setAccessible(true);
        b.received().clear(); // drop the "Sarvam API key not configured" notice from connecting
        return new Upstream(ws, (WebSocket.Listener) c.newInstance(h, b.session()), sent);
    }

    @SuppressWarnings("unchecked")
    private String buffered(Browser b) throws Exception {
        Field f = VoiceStreamHandler.class.getDeclaredField("transcriptBuffers");
        f.setAccessible(true);
        StringBuilder sb = ((Map<String, StringBuilder>) f.get(handler())).get(b.session().getId());
        return sb == null ? null : sb.toString();
    }

    private void fromBrowser(Browser b, String payload) throws Exception {
        handler().handleMessage(b.session(), new TextMessage(payload));
    }

    private static void waitFor(Browser b, String type, long ms) throws InterruptedException {
        long end = System.currentTimeMillis() + ms;
        while (System.currentTimeMillis() < end && b.ofType(type).isEmpty()) Thread.sleep(20);
    }

    private static String quantities(List<JsonNode> msgs) {
        List<String> out = new ArrayList<>();
        for (JsonNode m : msgs) for (JsonNode p : m.path("products")) out.add(p.path("matchedName").asString() + " x" + p.path("quantity").asInt());
        return out.toString();
    }

    @AfterEach
    void close() {
        for (WebSocketSession s : opened) handler().afterConnectionClosed(s, CloseStatus.NORMAL);
    }

    /** Control: the transcript reaches the server before the silence flush. The harness produces a final result. */
    @Test
    void transcriptBeforeFlushIsFinalised() throws Exception {
        product(firmA, "Maggi Masala", new BigDecimal("12"), 100);
        Browser b = connect();
        Upstream u = attachUpstream(b);

        fromBrowser(b, "{\"audio\":{\"data\":\"AAAA\",\"encoding\":\"audio/wav\",\"sample_rate\":16000}}");
        u.transcript("paanch maggi");
        waitFor(b, "interim_result", 5000);
        fromBrowser(b, "{\"type\":\"flush\"}");
        waitFor(b, "result", 5000);

        log("AS-11 control", "upstream got " + u.sent().size() + " messages; browser got " + b.types()
                + "; interim=" + quantities(b.ofType("interim_result")) + " result=" + quantities(b.ofType("result")));
        assertThat(quantities(b.ofType("result"))).isEqualTo("[Maggi Masala x5]");
    }

    /** The finding: the speech service answers the flush with the transcript, after the handler already looked. */
    @Test
    void transcriptThatAnswersTheFlushIsFinalised() throws Exception {
        product(firmA, "Maggi Masala", new BigDecimal("12"), 100);
        Browser b = connect();
        Upstream u = attachUpstream(b);

        fromBrowser(b, "{\"audio\":{\"data\":\"AAAA\",\"encoding\":\"audio/wav\",\"sample_rate\":16000}}");
        fromBrowser(b, "{\"type\":\"flush\"}");             // silence flush; handler reads the (empty) buffer now
        List<String> afterFlush = new ArrayList<>(b.types());
        boolean flushForwarded = u.sent().stream().anyMatch(m -> m.contains("\"flush\""));
        u.transcript("paanch maggi");                       // the speech service's answer to that flush
        waitFor(b, "interim_result", 5000);
        waitFor(b, "result", 2000);
        List<JsonNode> results = new ArrayList<>(b.ofType("result"));
        String pending = buffered(b);

        log("AS-11", "flush forwarded upstream=" + flushForwarded + "; browser messages right after flush=" + afterFlush);
        log("AS-11", "after the late transcript: browser got " + b.types() + "; interim=" + quantities(b.ofType("interim_result"))
                + " (quantity 0 -> the cart shows 1); final results=" + quantities(results)
                + "; transcript left unparsed in the buffer=\"" + pending + "\"");

        // What the next flush (the next utterance's, or a stop while still "speaking") does with it.
        fromBrowser(b, "{\"type\":\"flush\"}");
        waitFor(b, "result", 3000);
        log("AS-11", "a second flush later finalises it: results=" + quantities(b.ofType("result")));

        assertThat(quantities(results)).as("final result for \"paanch maggi\" after its flush").isEqualTo("[Maggi Masala x5]");
    }
}
