package com.server.astra;

import tools.jackson.databind.JsonNode;
import com.server.handler.VoiceStreamHandler;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.test.util.AopTestUtils;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;

import javax.sql.DataSource;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.WebSocket;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Function;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * Shared helpers for the checks of the 25 Oct round-2 "Astra" review (R2-n). Extends
 * {@link AstraTestBase} without adding spy beans, so every R2F*Test and Astra*Test share one
 * Spring context (local munim_test only).
 * <p>
 * Each test asserts the CORRECT behaviour: a failing test means the finding is true.
 */
abstract class R2TestBase extends AstraTestBase {

    @Autowired protected DataSource dataSource;
    @Autowired private VoiceStreamHandler handlerBean;

    private final List<WebSocketSession> opened = new ArrayList<>();
    private final List<HttpServer> servers = new ArrayList<>();
    private final List<Connection> lockConnections = new ArrayList<>();

    protected static void r2(int n, String line) {
        System.out.println("[R2 R2-" + n + "] " + line);
    }

    // ------------------------------------------------------------------ voice (as in AS-11)

    protected VoiceStreamHandler handler() {
        return AopTestUtils.getUltimateTargetObject(handlerBean);
    }

    /** The browser side: a signed-in socket for firm A whose outgoing messages are recorded. */
    protected record Browser(WebSocketSession session, List<JsonNode> received) {
        List<String> types() {
            return received.stream().map(m -> m.path("type").asString() + "#" + m.path("utterance").asString("")).toList();
        }

        List<JsonNode> ofType(String type) {
            return received.stream().filter(m -> type.equals(m.path("type").asString())).toList();
        }
    }

    /** The fake speech service: what the handler sent it, and the handler's listener for its replies. */
    protected record Upstream(WebSocket ws, WebSocket.Listener listener, List<String> sent) {
        void transcript(String text) {
            listener.onText(ws, "{\"type\":\"data\",\"data\":{\"transcript\":\"" + text + "\"}}", true);
        }

        /** Sarvam's signals for a stretch of speech (its words come after them). */
        void speech() {
            listener.onText(ws, "{\"type\":\"events\",\"data\":{\"signal_type\":\"START_SPEECH\"}}", true);
            listener.onText(ws, "{\"type\":\"events\",\"data\":{\"signal_type\":\"END_SPEECH\"}}", true);
        }
    }

    protected WebSocketSession browserSession(String tag) {
        WebSocketSession s = mock(WebSocketSession.class);
        when(s.getId()).thenReturn(tag + "-" + run + "-" + seq());
        when(s.getUri()).thenReturn(URI.create("ws://localhost/ws/voice?shopId=" + firmA.getId()));
        HttpHeaders h = new HttpHeaders();
        h.add(HttpHeaders.COOKIE, "jwt=" + cookie(owner).getValue());
        h.add(HttpHeaders.HOST, "localhost");
        when(s.getHandshakeHeaders()).thenReturn(h);
        when(s.isOpen()).thenReturn(true);
        return s;
    }

    protected Browser connect(String tag) throws Exception {
        WebSocketSession s = browserSession(tag);
        List<JsonNode> received = new CopyOnWriteArrayList<>();
        doAnswer(inv -> {
            received.add(json.readTree(((TextMessage) inv.getArgument(0)).getPayload()));
            return null;
        }).when(s).sendMessage(any());
        handler().afterConnectionEstablished(s);
        opened.add(s);
        verify(s, never()).close(any());
        return new Browser(s, received);
    }

    /** A fake upstream socket that records what the handler sends it. */
    protected static WebSocket fakeUpstreamSocket(List<String> sent) {
        WebSocket ws = mock(WebSocket.class);
        when(ws.sendText(any(), anyBoolean())).thenAnswer(inv -> {
            sent.add(inv.getArgument(0).toString());
            return CompletableFuture.completedFuture(ws);
        });
        when(ws.sendClose(anyInt(), anyString())).thenReturn(CompletableFuture.completedFuture(ws));
        return ws;
    }

    /** Puts a fake speech-service connection in place for this browser, as a finished handshake would. */
    @SuppressWarnings("unchecked")
    protected Upstream attachUpstream(Browser b) throws Exception {
        VoiceStreamHandler h = handler();
        List<String> sent = new CopyOnWriteArrayList<>();
        WebSocket ws = fakeUpstreamSocket(sent);
        Field conns = VoiceStreamHandler.class.getDeclaredField("sarvamConnections");
        conns.setAccessible(true);
        ((Map<String, WebSocket>) conns.get(h)).put(b.session().getId(), ws);
        Class<?> listenerClass = Class.forName(VoiceStreamHandler.class.getName() + "$SarvamListener");
        Constructor<?> c = listenerClass.getDeclaredConstructor(VoiceStreamHandler.class, WebSocketSession.class);
        c.setAccessible(true);
        b.received().clear(); // drop the "Sarvam API key not configured" notice from connecting
        return new Upstream(ws, (WebSocket.Listener) c.newInstance(h, b.session()), sent);
    }

    protected void fromBrowser(Browser b, String payload) throws Exception {
        handler().handleMessage(b.session(), new TextMessage(payload));
    }

    protected static void waitFor(Browser b, String type, long ms) throws InterruptedException {
        long end = System.currentTimeMillis() + ms;
        while (System.currentTimeMillis() < end && b.ofType(type).isEmpty()) Thread.sleep(20);
    }

    protected static void waitForCount(Browser b, String type, int count, long ms) throws InterruptedException {
        long end = System.currentTimeMillis() + ms;
        while (System.currentTimeMillis() < end && b.ofType(type).size() < count) Thread.sleep(20);
    }

    protected static String products(List<JsonNode> msgs) {
        List<String> out = new ArrayList<>();
        for (JsonNode m : msgs) {
            for (JsonNode p : m.path("products")) {
                out.add("u" + m.path("utterance").asString() + ":" + p.path("action").asString() + " "
                        + p.path("matchedName").asString() + " x" + p.path("quantity").asInt());
            }
        }
        return out.toString();
    }

    @AfterEach
    void closeVoiceAndServers() throws Exception {
        for (WebSocketSession s : opened) handler().afterConnectionClosed(s, CloseStatus.NORMAL);
        opened.clear();
        for (HttpServer s : servers) s.stop(0);
        servers.clear();
        for (Connection c : lockConnections) {
            try {
                if (!c.isClosed()) {
                    c.rollback();
                    c.close();
                }
            } catch (Exception ignored) {
                // already gone
            }
        }
        lockConnections.clear();
    }

    // ------------------------------------------------------------------ fake AI endpoint

    /**
     * A local OpenAI-compatible chat endpoint (127.0.0.1, random port): every POST is answered
     * with {@code {"choices":[{"message":{"content": <content(requestBody)>}}]}}.
     * Returns the URL; the request bodies it saw are added to {@code seen}.
     */
    protected String fakeChatEndpoint(Function<String, String> content, List<String> seen) throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/chat/completions", ex -> {
            String req = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            seen.add(req);
            String body = json.writeValueAsString(Map.of("choices",
                    List.of(Map.of("message", Map.of("content", content.apply(req))))));
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().add("Content-Type", "application/json");
            ex.sendResponseHeaders(200, bytes.length);
            ex.getResponseBody().write(bytes);
            ex.close();
        });
        server.start();
        servers.add(server);
        return "http://127.0.0.1:" + server.getAddress().getPort() + "/v1/chat/completions";
    }

    // ------------------------------------------------------------------ database row locks

    /**
     * Opens a separate transaction holding a row lock ({@code SELECT 1 FROM <table> WHERE id = ?
     * <mode>}). Release it with {@link #release}. Used to hold a request at a chosen lock.
     */
    protected Connection holdRow(String table, long id, String mode) throws Exception {
        Connection c = dataSource.getConnection();
        c.setAutoCommit(false);
        lockConnections.add(c);
        try (PreparedStatement ps = c.prepareStatement("SELECT 1 FROM " + table + " WHERE id = ? " + mode)) {
            ps.setLong(1, id);
            ps.executeQuery().close();
        }
        return c;
    }

    protected static void release(Connection c) throws Exception {
        c.rollback();
        c.close();
    }

    /** Requests of this database waiting on a lock whose SQL matches {@code like} (ILIKE). */
    protected int lockWaiters(String like) {
        return jdbc.queryForObject("SELECT count(*) FROM pg_stat_activity WHERE datname = current_database()"
                + " AND wait_event_type = 'Lock' AND query ILIKE ?", Integer.class, like);
    }

    /** Waits up to {@code ms} for at least {@code n} lock waiters; returns how many there were. */
    protected int awaitLockWaiters(String like, int n, long ms) throws InterruptedException {
        long end = System.currentTimeMillis() + ms;
        int w = lockWaiters(like);
        while (w < n && System.currentTimeMillis() < end) {
            Thread.sleep(20);
            w = lockWaiters(like);
        }
        return w;
    }
}
