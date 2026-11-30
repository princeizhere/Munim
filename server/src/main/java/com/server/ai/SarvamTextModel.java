package com.server.ai;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.net.http.HttpClient;
import java.time.Duration;

/**
 * Sarvam's chat model (SARVAM_CHAT_MODEL, the voice parser's) held to a schema: json_schema sent,
 * the answer checked and asked for once more on a miss ({@link SarvamChat}).
 */
@Service
@ConditionalOnAiProvider(value = AiProvider.SARVAM, job = AiJob.DOCUMENTS)
public class SarvamTextModel implements TextModel {

    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    private final String apiKey;
    private final String url;
    private final String model;
    private final String importModel;
    /** Import text calls side by side, all reads together (sarvam.import.calls-at-once): about 8 at once got 429s. */
    private final int importCallsAtOnce;

    public SarvamTextModel(String apiKey, String url, String model) {
        this(apiKey, url, model, model, 2);
    }

    @org.springframework.beans.factory.annotation.Autowired
    public SarvamTextModel(@Value("${sarvam.api.key:}") String apiKey,
                           @Value("${sarvam.llm.api.url:https://api.sarvam.ai/v1/chat/completions}") String url,
                           @Value("${sarvam.llm.model}") String model,
                           @Value("${sarvam.import.model:${sarvam.llm.model}}") String importModel,
                           @Value("${sarvam.import.calls-at-once:6}") int importCallsAtOnce) {
        this.apiKey = apiKey;
        this.url = url;
        this.model = model;
        this.importModel = importModel;
        this.importCallsAtOnce = Math.max(1, importCallsAtOnce);
    }

    @Override
    public int importCallsAtOnce() {
        return importCallsAtOnce;
    }

    @Override
    public String importModel() {
        return importModel;
    }

    @Override
    public String importChat(String system, String user, int maxTokens, Duration timeout, AnswerSchema schema) throws Exception {
        return SarvamChat.chat(http, url, apiKey, importModel, system, user, maxTokens, timeout, schema);
    }

    @Override
    public String name() {
        return "Sarvam";
    }

    @Override
    public String model() {
        return model;
    }

    @Override
    public boolean configured() {
        return apiKey != null && !apiKey.isBlank();
    }

    @Override
    public String chat(String system, String user, int maxTokens, Duration timeout, AnswerSchema schema) throws Exception {
        return SarvamChat.chat(http, url, apiKey, model, system, user, maxTokens, timeout, schema);
    }
}
