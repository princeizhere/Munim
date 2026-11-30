package com.server.service;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import com.server.ai.AiJob;
import com.server.ai.AiProvider;
import com.server.ai.ConditionalOnAiProvider;
import com.server.ai.SpeechToText;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.http.*;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.RestTemplate;

import java.time.Duration;

/** Sarvam's speech-to-text for one recorded clip (SARVAM_STT_MODEL, saaras:v3; Hindi transliterated to Roman letters). */
@Service
@ConditionalOnAiProvider(value = AiProvider.SARVAM, job = AiJob.VOICE)
@Slf4j
public class SarvamTranscriptionService implements SpeechToText {

    private static final String SARVAM_STT_URL = "https://api.sarvam.ai/speech-to-text";

    @Value("${sarvam.api.key:}")
    private String apiKey;

    /** Speech-to-text model (SARVAM_STT_MODEL), the live socket's too. */
    @Value("${sarvam.stt.model}")
    private String model;

    /** Never waits on Sarvam for ever, as OpenAiClient's file calls don't: a hung call would hold a request thread. */
    private final RestTemplate restTemplate = new RestTemplate(timeouts());
    private final ObjectMapper objectMapper = new ObjectMapper();

    private static SimpleClientHttpRequestFactory timeouts() {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofSeconds(10));
        factory.setReadTimeout(Duration.ofSeconds(60));
        return factory;
    }

    @Override
    public String transcribe(byte[] audio, String filename) {
        if (apiKey == null || apiKey.isBlank()) {
            throw new IllegalStateException("Sarvam API key not configured. Set SARVAM_API_KEY environment variable.");
        }

        try {
            ByteArrayResource fileResource = new ByteArrayResource(audio) {
                @Override
                public String getFilename() {
                    return filename;
                }
            };

            MultiValueMap<String, Object> body = new LinkedMultiValueMap<>();
            body.add("file", fileResource);
            body.add("model", model);
            body.add("language_code", "hi-IN");
            body.add("mode", "translit");

            HttpHeaders headers = new HttpHeaders();
            headers.setContentType(MediaType.MULTIPART_FORM_DATA);
            headers.set("api-subscription-key", apiKey);

            HttpEntity<MultiValueMap<String, Object>> request = new HttpEntity<>(body, headers);

            ResponseEntity<String> response = restTemplate.exchange(
                    SARVAM_STT_URL, HttpMethod.POST, request, String.class);

            if (response.getStatusCode().is2xxSuccessful() && response.getBody() != null) {
                JsonNode json = objectMapper.readTree(response.getBody());
                String transcript = json.path("transcript").asString("");
                log.info("[Sarvam] Transcribed {} chars", transcript.length()); // never the words: customers and amounts
                return transcript;
            }

            log.error("[Sarvam] Non-200 response: {}", response.getStatusCode());
            return "";

        } catch (Exception e) {
            log.error("[Sarvam] Transcription failed: {}", e.getMessage());
            throw new RuntimeException("Speech transcription failed", e);
        }
    }
}
