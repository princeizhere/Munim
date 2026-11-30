package com.server.ai;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.Map;

/**
 * Reads photos with an OpenAI vision model (the documents job on OpenAI: AI_DOCUMENTS_PROVIDER, else AI_PROVIDER); the counterpart of
 * BillImageParserService (Sarvam). The model is OPENAI_VISION_MODEL, gpt-6.1-terra: the cheapest
 * that reads handwriting well (3 Nov 2026: gpt-6-luna, a tenth of the price, read printed bills
 * perfectly but only 6 of 8 and 2 of 9 dues on two handwritten Hindi registers; terra 8 of 8 and 8
 * of 9). The answer is held to the reader's schema (structured outputs) and unwrapped to its array.
 * <p>
 * Photos think at their own reasoning effort (OPENAI_VISION_REASONING_EFFORT, low by default; owner,
 * 30 Oct 2026): at low, handwritten Hindi digits read better (two Hindi register pages: 16 of 17
 * lines right) for about 2 s more a page. Voice keeps OPENAI_REASONING_EFFORT (none), so it's as
 * fast as before.
 */
@Service
@ConditionalOnAiProvider(value = AiProvider.OPENAI, job = AiJob.DOCUMENTS)
@Slf4j
public class OpenAiVisionModel implements VisionModel {

    /** As for Sarvam: a full register page takes a while (ai.vision.timeout-seconds, 300 s by default). */
    static final long DEFAULT_TIMEOUT_SECONDS = 300;
    /**
     * Answer tokens added when the model thinks (any effort but none): its thinking counts against
     * max_completion_tokens, and would otherwise leave a long page's JSON cut off. Only a ceiling:
     * what isn't used isn't paid for.
     */
    static final int REASONING_ROOM = 2048;

    private final OpenAiClient openAi;
    private final String model;
    /** The reasoning effort for photos; null: the client's (OPENAI_REASONING_EFFORT); blank: none sent. */
    private final String effort;
    /** The image's detail (OPENAI_VISION_DETAIL): high, low or auto; high for anything else. */
    private final String detail;
    /** How long one photo may take: ai.vision.timeout-seconds (AI_VISION_TIMEOUT_SECONDS). */
    private final Duration timeout;

    public OpenAiVisionModel(OpenAiClient openAi, String model, String effort) {
        this(openAi, model, effort, "high");
    }

    public OpenAiVisionModel(OpenAiClient openAi, String model, String effort, String detail) {
        this(openAi, model, effort, detail, DEFAULT_TIMEOUT_SECONDS);
    }

    @Autowired
    public OpenAiVisionModel(OpenAiClient openAi, @Value("${openai.vision.model}") String model,
                             @Value("${openai.vision.reasoning-effort:low}") String effort,
                             @Value("${openai.vision.detail:high}") String detail,
                             @Value("${ai.vision.timeout-seconds:300}") long timeoutSeconds) {
        this.openAi = openAi;
        this.timeout = Duration.ofSeconds(Math.max(1, timeoutSeconds));
        this.model = model;
        this.effort = effort == null ? "" : effort.trim();
        String d = detail == null ? "" : detail.trim().toLowerCase(java.util.Locale.ROOT);
        this.detail = d.equals("low") || d.equals("auto") ? d : "high"; // anything else would be OpenAI's 400
    }

    /** At the client's reasoning effort (OPENAI_REASONING_EFFORT), as before photos had their own. */
    public OpenAiVisionModel(OpenAiClient openAi, String model) {
        this.openAi = openAi;
        this.model = model;
        this.effort = null;
        this.detail = "high";
        this.timeout = Duration.ofSeconds(DEFAULT_TIMEOUT_SECONDS);
    }

    /** The read timeout for one photo. */
    public Duration timeout() {
        return timeout;
    }

    /** The effort sent with each photo ("low"; empty: none, the model's default). */
    String effort() {
        return effort != null ? effort : openAi.reasoningEffort();
    }

    @Override
    public String setting() {
        String e = effort();
        return model + ", reasoning effort " + (e.isEmpty() ? "not sent (the model's default)" : e);
    }

    @Override
    public String name() {
        return "OpenAI";
    }

    @Override
    public boolean configured() {
        return openAi.configured();
    }

    @Override
    public String read(byte[] image, String contentType, String prompt, String instruction, int tokens,
                       AnswerSchema schema) throws Exception {
        String dataUrl = "data:" + contentType + ";base64," + Base64.getEncoder().encodeToString(image);
        // The same message as Sarvam's: the image first, then the instruction. High detail (by
        // default): a register page is small handwriting, line after line.
        List<Map<String, Object>> content = List.of(
                Map.of("type", "image_url", "image_url", Map.of("url", dataUrl, "detail", detail)),
                Map.of("type", "text", "text", instruction));

        String e = effort();
        int maxTokens = e.equalsIgnoreCase("none") ? tokens : tokens + REASONING_ROOM;
        log.info("[OpenAI-Vision] Sending {} bytes ({}) to {} (reasoning effort {}, detail {})", image.length, contentType,
                model, e.isEmpty() ? "default" : e, detail);
        long started = System.nanoTime();
        String answer = OpenAiClient.stripFence(openAi.chat(model, prompt, content, maxTokens, timeout, schema, e));
        // never the text: customers and amounts
        log.info("[OpenAI-Vision] Model returned {} chars in {} ms", answer.length(), (System.nanoTime() - started) / 1_000_000);
        return answer;
    }
}
