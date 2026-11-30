package com.server.astra;

import com.server.model.FirmRole;
import com.server.model.User;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketHttpHeaders;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.client.standard.StandardWebSocketClient;
import org.springframework.web.socket.handler.TextWebSocketHandler;

import java.net.URI;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * AS-26: the voice socket and the REST voice endpoints take the same people. Voice is used on
 * Billing (BILLING_CREATE) and, since 6 Nov 2026, on Take Order (ORDERS_MANAGE, which every firm
 * role has): an Accountant, who can take orders but not bill, may use both.
 */
class Astra26VoiceSocketRoleTest extends AstraTestBase {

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

    private WebSocketSession open(User u, Watcher w) throws Exception {
        WebSocketHttpHeaders headers = new WebSocketHttpHeaders();
        headers.add("Cookie", "jwt=" + cookie(u).getValue());
        return new StandardWebSocketClient()
                .execute(w, headers, URI.create("ws://localhost:" + port + "/ws/voice?shopId=" + firmA.getId()))
                .get(10, TimeUnit.SECONDS);
    }

    @Test
    void control_aCashierMayUseIt() throws Exception {
        Watcher w = new Watcher();
        WebSocketSession s = open(cashier, w);
        // Allowed: the server answers (no speech key in tests, so it reports that) and stays open.
        String first = w.firstMessage.get(10, TimeUnit.SECONDS);
        log("AS-26", "control: socket as CASHIER -> open=" + s.isOpen() + ", first message: " + first);
        assertThat(s.isOpen()).isTrue();
        s.close();
    }
}
