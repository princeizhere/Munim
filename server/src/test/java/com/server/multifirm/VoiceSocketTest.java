package com.server.multifirm;

import com.server.model.Shop;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpHeaders;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketExtension;
import org.springframework.web.socket.WebSocketHandler;
import org.springframework.web.socket.WebSocketHttpHeaders;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.client.standard.StandardWebSocketClient;
import org.springframework.web.socket.handler.TextWebSocketHandler;

import java.net.URI;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

/**
 * The voice socket checks the firm on connect (on a firm's own address, that firm),
 * and closes when access is removed.
 */
class VoiceSocketTest extends MultiFirmTestBase {

    @LocalServerPort private int port;

    private static class Watcher extends TextWebSocketHandler {
        final CompletableFuture<CloseStatus> closed = new CompletableFuture<>();
        final CompletableFuture<String> firstMessage = new CompletableFuture<>();

        @Override
        protected void handleTextMessage(WebSocketSession session, TextMessage message) {
            firstMessage.complete(message.getPayload());
        }

        @Override
        public void afterConnectionClosed(WebSocketSession session, CloseStatus status) {
            closed.complete(status);
        }
    }

    private WebSocketSession open(com.server.model.User u, Long shopId, Watcher w) throws Exception {
        WebSocketHttpHeaders headers = new WebSocketHttpHeaders();
        headers.add("Cookie", "jwt=" + cookie(u).getValue());
        String q = shopId != null ? "?shopId=" + shopId : "";
        return new StandardWebSocketClient()
                .execute(w, headers, URI.create("ws://localhost:" + port + "/ws/voice" + q))
                .get(10, TimeUnit.SECONDS);
    }

    /**
     * Opens the socket with this Cookie header, as if the page were on {@code host}
     * (null = localhost); the connection itself still goes to localhost. Spring's
     * client drops a Host header given to {@code execute}, so it's put back afterwards,
     * where Tomcat's client takes it as the handshake's Host.
     */
    private WebSocketSession open(String cookieHeader, String host, Long shopId, Watcher w) throws Exception {
        WebSocketHttpHeaders headers = new WebSocketHttpHeaders();
        headers.add("Cookie", cookieHeader);
        StandardWebSocketClient client = new StandardWebSocketClient() {
            @Override
            protected CompletableFuture<WebSocketSession> executeInternal(WebSocketHandler handler, HttpHeaders sent,
                    URI uri, List<String> protocols, List<WebSocketExtension> extensions, Map<String, Object> attributes) {
                if (host != null) sent.set(HttpHeaders.HOST, host);
                return super.executeInternal(handler, sent, uri, protocols, extensions, attributes);
            }
        };
        String q = shopId != null ? "?shopId=" + shopId : "";
        return client.execute(w, headers, URI.create("ws://localhost:" + port + "/ws/voice" + q))
                .get(10, TimeUnit.SECONDS);
    }

    private static String hostOf(Shop firm) {
        return firm.getSubdomain() + ".munim.test";
    }

    @Test
    void refusedForAFirmThePersonWasNotGiven() throws Exception {
        Watcher w = new Watcher();
        open(cashier, firmB.getId(), w);
        assertThat(w.closed.get(10, TimeUnit.SECONDS).getCode()).isEqualTo(CloseStatus.POLICY_VIOLATION.getCode());
    }

    @Test
    void ownerWithTwoFirmsMustNameOne() throws Exception {
        Watcher w = new Watcher();
        open(owner, null, w);
        assertThat(w.closed.get(10, TimeUnit.SECONDS).getCode()).isEqualTo(CloseStatus.POLICY_VIOLATION.getCode());
    }

    @Test
    void liveSessionClosesWhenAccessIsRemoved() throws Exception {
        Watcher w = new Watcher();
        WebSocketSession s = open(mixed, firmB.getId(), w);
        // Allowed: the server answers (no speech key in tests, so it reports that).
        assertThat(w.firstMessage.get(10, TimeUnit.SECONDS)).contains("error");
        assertThat(s.isOpen()).isTrue();

        call(owner, null, put("/api/v1/people/" + mixed.getId() + "/firms"),
                Map.of("firms", List.of(Map.of("shopId", firmA.getId(), "role", "CASHIER"))));
        assertThat(w.closed.get(10, TimeUnit.SECONDS).getCode()).isEqualTo(CloseStatus.POLICY_VIOLATION.getCode());
    }

    // ─────────────────────────────────────────────── Firm web addresses ──

    @Test
    void onAFirmsAddress_anotherFirmIsRefused() throws Exception {
        // The owner may open both A and B: only the address makes A wrong here.
        Watcher w = new Watcher();
        open("jwt=" + cookie(owner).getValue(), hostOf(firmB), firmA.getId(), w);
        CloseStatus status = w.closed.get(10, TimeUnit.SECONDS);
        assertThat(status.getCode()).isEqualTo(CloseStatus.POLICY_VIOLATION.getCode());
        assertThat(status.getReason()).isEqualTo("This page belongs to another firm");
    }

    @Test
    void onAFirmsAddress_withNoFirmNamed_thatFirmIsUsed() throws Exception {
        // M works in A and B: without the address the socket couldn't tell which (see ownerWithTwoFirmsMustNameOne).
        Watcher w = new Watcher();
        WebSocketSession s = open("jwt=" + cookie(mixed).getValue(), hostOf(firmB), null, w);
        assertThat(w.firstMessage.get(10, TimeUnit.SECONDS)).contains("error");
        assertThat(s.isOpen()).isTrue();

        // And it is B: losing B closes it.
        call(owner, null, put("/api/v1/people/" + mixed.getId() + "/firms"),
                Map.of("firms", List.of(Map.of("shopId", firmA.getId(), "role", "CASHIER"))));
        assertThat(w.closed.get(10, TimeUnit.SECONDS).getCode()).isEqualTo(CloseStatus.POLICY_VIOLATION.getCode());
    }

    @Test
    void noFirmAtTheAddress_isRefused() throws Exception {
        Watcher w = new Watcher();
        open("jwt=" + cookie(owner).getValue(), "nobody-" + run + ".munim.test", firmA.getId(), w);
        CloseStatus status = w.closed.get(10, TimeUnit.SECONDS);
        assertThat(status.getCode()).isEqualTo(CloseStatus.POLICY_VIOLATION.getCode());
        assertThat(status.getReason()).isEqualTo("No firm at this address");
    }

    @Test
    void aBadCookieBeforeAGoodOne_isAccepted() throws Exception {
        Watcher w = new Watcher();
        WebSocketSession s = open("jwt=bad; jwt=" + cookie(cashier).getValue(), null, firmA.getId(), w);
        assertThat(w.firstMessage.get(10, TimeUnit.SECONDS)).contains("error");
        assertThat(s.isOpen()).isTrue();
    }
}
