package com.server.service;

import com.server.ai.AiJob;
import com.server.ai.AiProvider;
import com.server.ai.AnswerSchema;
import com.server.ai.ConditionalOnAiProvider;
import com.server.ai.SarvamChat;
import com.server.ai.VisionModel;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.net.http.HttpClient;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.Map;

/**
 * The Sarvam vision model (AI_PROVIDER=sarvam): Sarvam's OpenAI-compatible chat completions with
 * the image as a base64 data URI (Sarvam takes no plain links), held to the reader's schema
 * ({@link SarvamChat}: json_schema, checked, asked once more on a miss). OpenAiVisionModel is its
 * OpenAI counterpart; both give the readers the same answer shapes.
 * <p>
 * The model is SARVAM_VISION_MODEL, glm5.3-flash by default (3 Nov 2026): the cheapest Sarvam model
 * that read the test photos well (₹13.5 in / ₹45 out per 1M tokens, about ₹0.08-0.11 a page; the
 * 13-line Tally invoice 52 of 52 numbers right in 7 s, a handwritten Hindi register 7 of 8 dues).
 * gemma4 costs more a page (₹35 / ₹90) and read worse (50 of 52; 6 of 8 and 5 of 9 dues). Sarvam
 * Vision (Document AI Extract, ₹1 a page) is dearer and a submit-and-poll job, so it isn't used.
 */
@Service
@ConditionalOnAiProvider(value = AiProvider.SARVAM, job = AiJob.DOCUMENTS)
@Slf4j
public class BillImageParserService implements VisionModel {

    /** How long one photo may take (ai.vision.timeout-seconds, as for OpenAI): a full register page takes a while. */
    @Value("${ai.vision.timeout-seconds:300}")
    private long timeoutSeconds = 300;
    /**
     * Answer tokens added for the model's thinking (glm5.3-flash always thinks, and its thinking
     * counts against max_tokens), as OpenAiVisionModel adds: only a ceiling, what isn't used isn't paid for.
     */
    static final int REASONING_ROOM = 2048;

    @Value("${sarvam.api.key:}")
    private String apiKey;

    /** Off only when set so (sarvam.vision.enabled=false): photos then answer "isn't set up". */
    @Value("${sarvam.vision.enabled:true}")
    private boolean enabled;

    /** Sarvam's /v2 chat completions: its image models are there, not on /v1 (which takes text only). */
    @Value("${sarvam.vision.api.url:https://api.sarvam.ai/v2/chat/completions}")
    private String apiUrl;

    @Value("${sarvam.vision.model}")
    private String model;

    private final HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            .build();

    @Override
    public String name() {
        return "Sarvam";
    }

    /** Whether Sarvam can read photos: enabled (by default) and its key set. */
    @Override
    public boolean configured() {
        return enabled && apiKey != null && !apiKey.isBlank();
    }

    @Override
    public String setting() {
        return model;
    }

    /** The read timeout for one photo: ai.vision.timeout-seconds (AI_VISION_TIMEOUT_SECONDS), 300 s by default. */
    public Duration timeout() {
        return Duration.ofSeconds(Math.max(1, timeoutSeconds));
    }

    /**
     * Sends one image to the Sarvam vision model with {@code prompt} as the system prompt and
     * {@code instruction} as the user's text, held to {@code schema}, and returns the answer as
     * OpenAiVisionModel does: the bare list, or the whole object for a schema that keeps it.
     */
    @Override
    public String read(byte[] image, String contentType, String prompt, String instruction, int tokens,
                       AnswerSchema schema) throws Exception {
        String dataUrl = "data:" + contentType + ";base64," + Base64.getEncoder().encodeToString(image);
        // The same message as OpenAI's: the image first, then the instruction.
        List<Map<String, Object>> content = List.of(
                Map.of("type", "image_url", "image_url", Map.of("url", dataUrl)),
                Map.of("type", "text", "text", instruction));

        log.info("[Sarvam-Vision] Sending {} bytes ({}) to {}", image.length, contentType, model);
        long started = System.nanoTime();
        String answer = SarvamChat.chat(httpClient, apiUrl, apiKey, model, prompt, content, tokens + REASONING_ROOM, timeout(), schema);
        // never the text: customers and amounts
        log.info("[Sarvam-Vision] Model returned {} chars in {} ms", answer.length(), (System.nanoTime() - started) / 1_000_000);
        return answer;
    }
}
