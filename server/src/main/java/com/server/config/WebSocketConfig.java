package com.server.config;

import com.server.handler.VoiceStreamHandler;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.socket.config.annotation.EnableWebSocket;
import org.springframework.web.socket.config.annotation.WebSocketConfigurer;
import org.springframework.web.socket.config.annotation.WebSocketHandlerRegistry;
import org.springframework.web.socket.server.standard.ServletServerContainerFactoryBean;

import java.util.List;

@Configuration
@EnableWebSocket
@RequiredArgsConstructor
public class WebSocketConfig implements WebSocketConfigurer {

    private final VoiceStreamHandler voiceStreamHandler;

    /** Same allow-list as CORS (app.allowed-origins / APP_ALLOWED_ORIGINS). */
    @Value("${app.allowed-origins}")
    private List<String> allowedOrigins;

    @Override
    public void registerWebSocketHandlers(WebSocketHandlerRegistry registry) {
        registry.addHandler(voiceStreamHandler, "/ws/voice")
                .setAllowedOriginPatterns(allowedOrigins.stream()
                        .map(String::trim).filter(o -> !o.isEmpty()).toArray(String[]::new));
    }

    /**
     * WebSocket message size limits; a bigger message closes the socket with 1009 ("message
     * too big"). The voice socket's messages are text: an audio frame is 4096 samples of 16 kHz
     * PCM as base64 JSON, about 11 KB (Tomcat's default 8 KB is too small for it), and a flush
     * is a few bytes. 64 KB (VoiceStreamHandler.MAX_MESSAGE_CHARS) leaves room for a frame from
     * a microphone at a lower rate, without letting one message carry megabytes. Newer pages send
     * audio as binary raw PCM instead (8 KB a frame at 16 kHz): VoiceStreamHandler.MAX_BINARY_BYTES.
     */
    @Bean
    public ServletServerContainerFactoryBean createWebSocketContainer() {
        ServletServerContainerFactoryBean container = new ServletServerContainerFactoryBean();
        container.setMaxTextMessageBufferSize(VoiceStreamHandler.MAX_MESSAGE_CHARS);
        container.setMaxBinaryMessageBufferSize(VoiceStreamHandler.MAX_BINARY_BYTES);
        container.setMaxSessionIdleTimeout(600_000L);
        return container;
    }
}
