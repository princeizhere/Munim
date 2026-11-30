package com.server.service;

import com.server.ai.AiJob;
import com.server.ai.AiProvider;
import com.server.ai.AnswerSchema;
import com.server.ai.ConditionalOnAiProvider;
import com.server.ai.VoiceLlm;
import com.server.repository.ProductRepository;
import com.server.util.Amounts;
import com.server.util.Hinglish;
import com.server.util.Quantities;
import tools.jackson.core.JsonParser;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.DeserializationContext;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.deser.jdk.NumberDeserializers;
import tools.jackson.databind.module.SimpleModule;
import jakarta.annotation.PostConstruct;
import lombok.Data;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.Resource;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;

/**
 * Parses Hinglish billing transcripts into structured line items via Sarvam's
 * OpenAI-compatible chat completions endpoint (model: sarvam.llm.model, sarvam-105b-conversations).
 * Input is a transcript string; output is a List&lt;ParsedItem&gt;.
 * The catalogue shortlist ({@link #catalogSection}) and the reading of the answer
 * ({@link #stripFence}, {@link #items}) are shared with the OpenAI parser (OpenAiLlmParser).
 */
@Service
@ConditionalOnAiProvider(value = AiProvider.SARVAM, job = AiJob.VOICE)
@Slf4j
public class SarvamLlmParserService implements VoiceLlm {

    /** How many catalog names to offer the model as a shortlist. */
    private static final int CANDIDATE_LIMIT = 20;

    /**
     * Reads the model's answer (both providers). A key the prompt didn't ask for is passed over, not
     * a failure; a number outside {@link Amounts#withinModelBounds} reads as missing.
     */
    private static final ObjectMapper ANSWERS = JsonMapper.builder()
            .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
            .addModule(new SimpleModule("model-numbers").addDeserializer(BigDecimal.class, new ModelNumber()))
            .build();

    /**
     * A number in a model's answer, held to bounds before anything uses it, as a request's amounts
     * are (JacksonConfig): one outside them is null, so a quantity reads as 1 and a price as none.
     */
    private static final class ModelNumber extends NumberDeserializers.BigDecimalDeserializer {
        @Override
        public BigDecimal deserialize(JsonParser p, DeserializationContext ctxt) {
            BigDecimal value = super.deserialize(p, ctxt);
            return value != null && Amounts.withinModelBounds(value) ? value : null;
        }
    }

    private final ProductRepository productRepository;

    public SarvamLlmParserService(ProductRepository productRepository) {
        this.productRepository = productRepository;
    }

    @Value("${sarvam.api.key:}")
    private String apiKey;

    @Value("${sarvam.llm.api.url:https://api.sarvam.ai/v1/chat/completions}")
    private String apiUrl;

    @Value("${sarvam.llm.model}")
    private String model;

    @Value("${sarvam.llm.max.tokens:256}")
    private int maxTokens;

    @Value("${sarvam.llm.prompt.path:classpath:prompts/voice-parser-prompt.txt}")
    private Resource promptResource;

    private String systemPrompt;

    private final HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .build();

    private final ObjectMapper objectMapper = new ObjectMapper();

    @PostConstruct
    public void init() {
        try {
            systemPrompt = promptResource.getContentAsString(StandardCharsets.UTF_8);
            log.info("[Sarvam-LLM] Loaded system prompt from: {} ({} chars)",
                    promptResource.getFilename(), systemPrompt.length());
        } catch (Exception e) {
            log.error("[Sarvam-LLM] Failed to load prompt file: {}. Using empty prompt.", e.getMessage());
            systemPrompt = "";
        }
    }

    @Data
    public static class ParsedItem {
        private String product;
        private BigDecimal quantity = BigDecimal.ONE;
        private BigDecimal price;
        /** The big unit said with the quantity ("carton", "peti", "box"); null for pieces (15 Nov 2026). */
        private String unit;

        /** The quantity read, as the app takes it: at most 3 decimals (2.5 stays 2.5), and 1 when missing or not above 0. */
        public void tidyQuantity() {
            if (quantity != null && Quantities.decimals(quantity) > Quantities.MAX_SCALE) {
                quantity = quantity.setScale(Quantities.MAX_SCALE, RoundingMode.HALF_UP);
            }
            if (quantity == null || quantity.signum() <= 0) quantity = BigDecimal.ONE;
        }

        /**
         * The price read, to the paisa: a bill line takes at most 2 decimals. None when below 0 or
         * above Amounts.MAX_LINE (a misread: the bill couldn't be saved with it).
         */
        public void tidyPrice() {
            if (price != null && (price.signum() < 0 || price.compareTo(Amounts.MAX_LINE) > 0)) price = null;
            if (price != null && price.scale() > 2) price = price.setScale(2, RoundingMode.HALF_UP);
        }
    }

    /** Parses without catalog grounding — used where no shop context exists (e.g. bill images). */
    public List<ParsedItem> parse(String transcript) throws Exception {
        return parse(transcript, null);
    }

    /**
     * Parses a transcript, grounded in the shop's own catalog when a shopId is
     * given. Measured against sarvam-105b-conversations on a 7-utterance Hinglish
     * set, exact catalog-name output went from 0/7 ungrounded to 5/7 grounded, at
     * the same ~250ms. The near-misses come back as a correct prefix
     * ("Kitkat" for "Kitkat Rs 10"), which matchProducts() still resolves by price.
     */
    @Override
    public List<ParsedItem> parse(String transcript, Long shopId) throws Exception {
        if (apiKey == null || apiKey.isBlank()) {
            throw new IllegalStateException("Sarvam API key not configured");
        }

        if (transcript == null || transcript.isBlank()) {
            return List.of();
        }

        transcript = Hinglish.toRoman(transcript);
        String system = systemPrompt + catalogSection(productRepository, transcript, shopId);

        String requestBody = objectMapper.writeValueAsString(Map.of(
                "model", model,
                "max_tokens", maxTokens,
                "temperature", 0.0,
                "messages", List.of(
                        Map.of("role", "system", "content", system),
                        Map.of("role", "user", "content", transcript)
                )
        ));

        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(apiUrl))
                .header("Authorization", "Bearer " + apiKey)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(requestBody))
                .timeout(Duration.ofSeconds(10))
                .build();

        // Sizes only, never the words: a spoken order names customers and amounts.
        log.info("[Sarvam-LLM] Parsing {} chars", transcript.length());

        HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());

        if (response.statusCode() != 200) {
            // The status and size only: the provider's answer can echo the transcript (customers and amounts).
            log.error("[Sarvam-LLM] API error {} ({} chars)", response.statusCode(),
                    response.body() == null ? 0 : response.body().length());
            throw new RuntimeException("Sarvam LLM API returned " + response.statusCode());
        }

        // OpenAI-compatible shape: { "choices": [{ "message": { "content": "..." } }] }
        JsonNode root = objectMapper.readTree(response.body());
        String content = stripFence(root.path("choices").path(0).path("message").path("content").asString(""));

        log.info("[Sarvam-LLM] Answer of {} chars", content.length());

        return items(content);
    }

    /** Strip markdown fences if the model added them despite instructions. */
    public static String stripFence(String content) {
        content = content.trim();
        if (content.startsWith("```")) {
            content = content.replaceAll("^```\\w*\\n?", "").replaceAll("\\n?```$", "").trim();
        }
        return content;
    }

    /**
     * The model's answer as items, each quantity tidied; none for a blank answer. Read as
     * AnswerSchema#read does: the bare array (Sarvam's), {"items": [...]} (OpenAI's), in a code
     * fence or not. Throws when there's no list in it, so the regex parser takes over.
     */
    public static List<ParsedItem> items(String content) throws Exception {
        List<ParsedItem> items = ANSWERS.convertValue(AnswerSchema.VOICE_ORDER.read(content), new TypeReference<>() {});

        items.forEach(ParsedItem::tidyQuantity);

        return items;
    }

    /**
     * Shortlist of catalog names for this transcript, rendered as prompt text.
     * Only the handful of plausible products are sent — sending the whole
     * catalogue would add thousands of tokens of prefill to every command.
     * Returns "" when there is no shop context or nothing plausible matched, so
     * the parser degrades to its ungrounded behaviour rather than failing.
     */
    public static String catalogSection(ProductRepository productRepository, String transcript, Long shopId) {
        if (shopId == null) return "";
        transcript = Hinglish.toRoman(transcript);
        List<String> names;
        try {
            names = productRepository.findCandidateNamesForTranscript(shopId, transcript, CANDIDATE_LIMIT);
        } catch (Exception e) {
            log.warn("[LLM] candidate lookup failed, parsing ungrounded: {}", e.getMessage());
            return "";
        }
        if (names == null || names.isEmpty()) return "";

        // The "OVERRIDES rule 7" clause is load-bearing: rule 7 of the base prompt
        // tells the model to strip "rs" and numbers as noise, which made it answer
        // "Kitkat" when the only candidate was "Kitkat Rs 10". Resolving that
        // conflict took the measured score from 5/9 to 7/9.
        // So are the last two lines (27 Oct 2026): told to copy names exactly and to
        // answer null when nothing matched, Sarvam left "do kilo aata" out of "Do kilo
        // aata ek Maggi aur dhaai kilo cheeni" in 4 of 9 tries with "Aashirvaad Atta
        // 10kg" listed; with them, in none of 5. A name it gives as said is still matched
        // (spelt loosely) by CommandParserService#matchProducts.
        return "\n\nCATALOG — the shop stocks ONLY these products. The \"product\" field MUST be "
                + "copied EXACTLY from this list, character for character — including any size or "
                + "price suffix such as '100g', '1kg' or 'Rs 10'. This OVERRIDES rule 7: do NOT strip "
                + "'rs', numbers or units from a catalog name. Never invent a name and never return a "
                + "shortened or generic form.\n"
                + "If several entries share a base name and differ only by size or price "
                + "(e.g. 'Munch Rs 5' vs 'Munch Rs 10'), use the spoken price or size to choose; "
                + "if none was spoken, pick the cheapest.\n"
                + "Spellings differ: an item said in Hinglish is the catalog name that sounds like it "
                + "('aata' is 'Atta', 'cheeni' is 'Chini', 'maggi' is 'Maggi').\n"
                + "Never leave an item out: if nothing in this list matches an item, still list it, "
                + "with its name as said. Words that order nothing (a song, chatter, a greeting) are "
                + "not items: answer [].\n- "
                + String.join("\n- ", names);
    }
}
