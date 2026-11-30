package com.server.astra;

import tools.jackson.databind.JsonNode;
import com.server.handler.VoiceStreamHandler;
import com.server.security.JwtTokenProvider;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.MediaType;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketHttpHeaders;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.client.standard.StandardWebSocketClient;
import org.springframework.web.socket.handler.TextWebSocketHandler;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.net.URI;
import java.net.http.WebSocket;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.SoftAssertions.assertSoftly;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

/**
 * S-8 (security review 25 Oct): the voice socket checks the token's expiry only at the handshake
 * (VoiceStreamHandler.afterConnectionEstablished, JwtCookies.pick). It keeps the user, firm, sid
 * and issue time (lines 297-300), not the expiry. handleTextMessage (lines 417-460) relays audio
 * and flushes with no re-check, and stillAllowed (lines 701-718), used before parsing, checks
 * sign-out, password change and firm access, not expiry.
 * <p>
 * A real socket is opened with a cashier token that expires 4 s later. The speech service is
 * faked as in AS-11 (an upstream that records what reaches it, and the handler's own listener for
 * its replies). After the token has expired: audio, a flush, and the transcript of that flush.
 * Correct behaviour: once the token expires the socket is closed, and nothing sent after that is
 * relayed or parsed.
 */
class SecF8VoiceTokenExpiryTest extends R2TestBase {

    private static final long LIFETIME_MS = 4_000;

    @LocalServerPort private int port;
    @Value("${app.jwt.secret}") private String secret;

    static void sec(String line) {
        System.out.println("[SEC S-8] " + line);
    }

    private static class Client extends TextWebSocketHandler {
        final List<JsonNode> received = new CopyOnWriteArrayList<>();
        final CompletableFuture<CloseStatus> closed = new CompletableFuture<>();
        private final tools.jackson.databind.ObjectMapper json = new tools.jackson.databind.ObjectMapper();

        @Override
        protected void handleTextMessage(WebSocketSession session, TextMessage message) throws Exception {
            received.add(json.readTree(message.getPayload()));
        }

        @Override
        public void afterConnectionClosed(WebSocketSession session, CloseStatus status) {
            closed.complete(status);
        }

        List<String> types() {
            return received.stream().map(m -> m.path("type").asString()).toList();
        }
    }

    @SuppressWarnings("unchecked")
    private <T> T field(String name) throws Exception {
        Field f = VoiceStreamHandler.class.getDeclaredField(name);
        f.setAccessible(true);
        return (T) f.get(handler());
    }

    private static String audio(String tag) {
        return "{\"audio\":{\"data\":\"" + tag + "\",\"encoding\":\"audio/wav\",\"sample_rate\":16000}}";
    }

    private static boolean waitUntil(java.util.function.BooleanSupplier ok, long ms) throws InterruptedException {
        long end = System.currentTimeMillis() + ms;
        while (!ok.getAsBoolean() && System.currentTimeMillis() < end) Thread.sleep(20);
        return ok.getAsBoolean();
    }

    @Test
    void anExpiredTokenNoLongerDrivesTheVoiceSocket() throws Exception {
        product(firmA, "Maggi Masala", 12, 100);
        JwtTokenProvider shortLived = new JwtTokenProvider(secret, LIFETIME_MS);
        String token = shortLived.generateToken(cashier.getId(), cashier.getEmail(), null, null);
        java.time.Instant expiresAt = tokens.getExpiresAt(token);

        WebSocketHttpHeaders headers = new WebSocketHttpHeaders();
        headers.add("Cookie", "jwt=" + token);
        Client client = new Client();
        WebSocketSession socket = new StandardWebSocketClient()
                .execute(client, headers, URI.create("ws://localhost:" + port + "/ws/voice?shopId=" + firmA.getId()))
                .get(10, TimeUnit.SECONDS);
        try {
            // The server side of this socket, and a fake speech service for it.
            Map<String, Long> userIds = field("sessionUserIds");
            Map<String, WebSocketSession> sessions = field("sessions");
            String id = null;
            for (int i = 0; i < 100 && id == null; i++) {
                for (Map.Entry<String, Long> e : userIds.entrySet()) if (cashier.getId().equals(e.getValue())) id = e.getKey();
                if (id == null) Thread.sleep(20);
            }
            if (id == null) throw new AssertionError("server never accepted the socket; client got " + client.types());
            WebSocketSession server = sessions.get(id);
            List<String> sent = new CopyOnWriteArrayList<>();
            WebSocket upstream = fakeUpstreamSocket(sent);
            Map<String, WebSocket> conns = field("sarvamConnections");
            conns.put(id, upstream);
            Class<?> listenerClass = Class.forName(VoiceStreamHandler.class.getName() + "$SarvamListener");
            Constructor<?> c = listenerClass.getDeclaredConstructor(VoiceStreamHandler.class, WebSocketSession.class);
            c.setAccessible(true);
            WebSocket.Listener listener = (WebSocket.Listener) c.newInstance(handler(), server);

            // Before expiry: works as normal.
            socket.sendMessage(new TextMessage(audio("PRE_EXPIRY")));
            boolean preRelayed = waitUntil(() -> String.join(" ", sent).contains("PRE_EXPIRY"), 3_000);

            // Wait until the token has expired.
            long wait = expiresAt.toEpochMilli() - System.currentTimeMillis() + 1_500;
            if (wait > 0) Thread.sleep(wait);
            int restStatus = mvc.perform(get("/api/v1/products").cookie(new Cookie("jwt", token))
                    .header("X-Shop-Id", firmA.getId()).contentType(MediaType.APPLICATION_JSON)).andReturn().getResponse().getStatus();
            boolean openAtExpiry = socket.isOpen();

            int before = client.received.size();
            if (socket.isOpen()) {
                socket.sendMessage(new TextMessage(audio("POST_EXPIRY")));
                socket.sendMessage(new TextMessage("{\"type\":\"flush\"}"));
            }
            boolean audioRelayed = waitUntil(() -> String.join(" ", sent).contains("POST_EXPIRY"), 3_000);
            boolean flushRelayed = waitUntil(() -> sent.stream().anyMatch(m -> m.contains("\"flush\"")), 1_000);
            listener.onText(upstream, "{\"type\":\"data\",\"data\":{\"transcript\":\"do maggi\"}}", true);
            waitUntil(() -> client.types().contains("result"), 5_000);
            List<JsonNode> after = client.received.subList(before, client.received.size());
            List<String> results = after.stream().filter(m -> "result".equals(m.path("type").asString()))
                    .map(m -> m.path("text").asString() + " -> " + products(List.of(m))).toList();

            sec("cashier token lifetime " + LIFETIME_MS + " ms, expired at " + expiresAt + "; socket opened before that");
            sec("before expiry: audio relayed to the speech service: " + preRelayed);
            sec("~1.5 s after expiry: same token on REST GET /api/v1/products -> HTTP " + restStatus
                    + "; voice socket still open: " + openAtExpiry);
            sec("after expiry: audio relayed: " + audioRelayed + ", flush relayed: " + flushRelayed
                    + ", browser then got " + after.stream().map(m -> m.path("type").asString()).toList() + ", results " + results);
            sec("socket open at the end: " + socket.isOpen() + ", closed by server: "
                    + (client.closed.isDone() ? client.closed.getNow(null) : "no"));
            sec("expected: closed at expiry; nothing relayed or parsed after it");

            assertSoftly(s -> {
                s.assertThat(preRelayed).as("sanity: audio relayed before expiry").isTrue();
                s.assertThat(openAtExpiry).as("socket still open after the token expired").isFalse();
                s.assertThat(audioRelayed).as("audio relayed after the token expired").isFalse();
                s.assertThat(results).as("utterances parsed after the token expired").isEmpty();
            });
        } finally {
            if (socket.isOpen()) socket.close();
        }
    }
}
