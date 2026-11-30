package com.server.ai;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import com.server.handler.VoiceStreamHandler;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.util.List;
import java.util.Map;

/**
 * Sarvam's streaming speech-to-text (saaras:v3, Hindi transliterated to Roman letters). The
 * browser's audio messages are already in Sarvam's format and go through as sent.
 */
@Component
@ConditionalOnAiProvider(value = AiProvider.SARVAM, job = AiJob.VOICE)
@Slf4j
public class SarvamSpeechStream implements SpeechStream {

    /**
     * What a flush sends to Sarvam: always this, never the browser's message, which could carry
     * anything (and a lot of it).
     */
    static final String FLUSH = "{\"type\":\"flush\"}";

    // flush_signal=true: Sarvam acts on the browser's {"type":"flush"} (finishes transcribing
    // the audio so far at once) instead of ignoring it and waiting for its own silence detection.
    // vad_signals=true: it also says when it hears speech start and end (see SarvamLink).
    /** The socket's address for {@code model} (SARVAM_STT_MODEL). */
    static String url(String model) {
        return "wss://api.sarvam.ai/speech-to-text/ws"
            + "?language-code=hi-IN"
            // The model is the config file's (sarvam.stt.model); with none, Sarvam's own default.
            + (model == null || model.isBlank() ? "" : "&model=" + model.trim().replaceAll("[^A-Za-z0-9:._-]", ""))
            + "&mode=translit"
            + "&sample_rate=16000"
            + "&input_audio_codec=pcm_s16le"
            + "&flush_signal=true"
            + "&vad_signals=true";
    }

    @Value("${sarvam.api.key:}")
    private String apiKey;

    /** Speech-to-text model (sarvam.stt.model in application.properties, or SARVAM_STT_MODEL). */
    @Value("${sarvam.stt.model}")
    private String model;

    private final ObjectMapper objectMapper = new ObjectMapper();

    /**
     * One socket's link. Sarvam's speech signals (vad_signals) say whether it has heard speech
     * whose words it hasn't sent yet: START_SPEECH or END_SPEECH since its last transcript (measured
     * live, 31 Oct 2026: each stretch of speech is signalled, its words follow within about 0.1 s of
     * its end, and a beep or a cough is never signalled, nor answered).
     */
    private final class SarvamLink implements Link {
        /** Speech was signalled after the last transcript: its words are still to come. */
        private volatile boolean speechPending;

        @Override
        public List<String> opening() {
            return List.of();
        }

        @Override
        public String audio(String browserMessage) {
            return browserMessage;
        }

        @Override
        public String flush() {
            return FLUSH;
        }

        @Override
        public void flushUnsent() {
            // Sarvam answers flushes in order: one never sent is simply never answered.
        }

        @Override
        public boolean speechPending() {
            return speechPending;
        }

        @Override
        public void receive(String message, Heard heard) {
            try {
                log.debug("[VoiceWS/Sarvam] Received {} chars", message.length()); // never the words: customers and amounts
                JsonNode json = objectMapper.readTree(message);
                String type = json.path("type").asString("");

                if ("data".equals(type)) {
                    // Sarvam format: { "type": "data", "data": { "transcript": "..." } }
                    speechPending = false;
                    heard.transcript(json.path("data").path("transcript").asString(""), false);
                } else if ("events".equals(type)) {
                    // { "type": "events", "data": { "signal_type": "START_SPEECH" | "END_SPEECH" } }
                    speechPending = true;
                } else if ("error".equals(type)) {
                    String errMsg = json.path("data").path("message").asString("Unknown Sarvam error");
                    log.error("[VoiceWS/Sarvam] Error from Sarvam: {}", errMsg);
                    heard.error(errMsg);
                } else {
                    log.info("[VoiceWS/Sarvam] Unhandled type '{}'", type);
                }
            } catch (Exception e) {
                log.error("[VoiceWS/Sarvam] Error parsing message: {}", e.getMessage());
            }
        }
    }

    @Override
    public String name() {
        return "Sarvam";
    }

    @Override
    public boolean configured() {
        return apiKey != null && !apiKey.isBlank();
    }

    @Override
    public URI url() {
        return URI.create(url(model));
    }

    @Override
    public Map<String, String> headers() {
        // No part of the key is ever logged.
        return Map.of("Api-Subscription-Key", apiKey);
    }

    /** As tuned for Sarvam, which often sends the words before a flush ahead of it. */
    @Override
    public long answerWaitMs(boolean heard) {
        return heard ? VoiceStreamHandler.FLUSH_TRAILING_WAIT_MS : VoiceStreamHandler.FLUSH_ANSWER_WAIT_MS;
    }

    /**
     * No: Sarvam sends one transcript per stretch of speech, on its own end of speech or on a
     * flush, whichever comes first. Measured live (27 Oct 2026), the transcript came from 154 ms
     * before the flush to 171 ms after it; when it came before, the flush got nothing.
     */
    @Override
    public boolean answersEveryFlush() {
        return false;
    }

    @Override
    public Link open() {
        return new SarvamLink();
    }
}
