package com.server.ai;

import com.server.repository.ProductRepository;
import com.server.service.SarvamLlmParserService;
import com.server.service.SarvamLlmParserService.ParsedItem;
import com.server.util.Hinglish;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.Resource;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;

/**
 * The voice parser on an OpenAI chat model. Everything but the call is SarvamLlmParserService's:
 * the same prompt file, the same catalogue shortlist, and the same reading of the answer (decimal
 * quantities included), so both providers parse alike. The answer is held to
 * prompts/voice-parser-schema.json (structured outputs): {"items": [...]}, unwrapped to the list.
 */
@Service
@ConditionalOnAiProvider(value = AiProvider.OPENAI, job = AiJob.VOICE)
@Slf4j
public class OpenAiLlmParser implements VoiceLlm {

    /** As for Sarvam: past this the regex parser takes over. */
    private static final Duration TIMEOUT = Duration.ofSeconds(10);

    private final OpenAiClient openAi;
    private final ProductRepository productRepository;
    private final String model;
    private final int maxTokens;
    private final String systemPrompt;

    public OpenAiLlmParser(OpenAiClient openAi, ProductRepository productRepository,
                           @Value("${openai.chat.model}") String model,
                           @Value("${sarvam.llm.max.tokens:512}") int maxTokens,
                           @Value("${sarvam.llm.prompt.path:classpath:prompts/voice-parser-prompt.txt}") Resource prompt) {
        this.openAi = openAi;
        this.productRepository = productRepository;
        this.model = model;
        this.maxTokens = maxTokens;
        String text;
        try {
            text = prompt.getContentAsString(StandardCharsets.UTF_8);
            log.info("[OpenAI-LLM] Loaded system prompt from: {} ({} chars)", prompt.getFilename(), text.length());
        } catch (Exception e) {
            log.error("[OpenAI-LLM] Failed to load prompt file: {}. Using empty prompt.", e.getMessage());
            text = "";
        }
        this.systemPrompt = text;
    }

    @Override
    public List<ParsedItem> parse(String transcript, Long shopId) throws Exception {
        if (!openAi.configured()) {
            throw new IllegalStateException("OpenAI API key not configured");
        }
        if (transcript == null || transcript.isBlank()) {
            return List.of();
        }

        transcript = Hinglish.toRoman(transcript);
        String system = systemPrompt + SarvamLlmParserService.catalogSection(productRepository, transcript, shopId);
        // Sizes only, never the words: a spoken order names customers and amounts.
        log.info("[OpenAI-LLM] Parsing {} chars", transcript.length());
        String content = openAi.chat(model, system, transcript, maxTokens, TIMEOUT, AnswerSchema.VOICE_ORDER);
        log.info("[OpenAI-LLM] Answer of {} chars", content == null ? 0 : content.length());
        return SarvamLlmParserService.items(content);
    }
}
