package com.server.ai;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.time.Duration;

/** OpenAI's chat model (OPENAI_CHAT_MODEL) held to a schema by structured outputs (strict). */
@Service
@ConditionalOnAiProvider(value = AiProvider.OPENAI, job = AiJob.DOCUMENTS)
public class OpenAiTextModel implements TextModel {

    private final OpenAiClient openAi;
    private final String model;
    private final String importModel;

    public OpenAiTextModel(OpenAiClient openAi, @Value("${openai.chat.model}") String model) {
        this(openAi, model, model, 12);
    }

    private final int importCallsAtOnce;

    @org.springframework.beans.factory.annotation.Autowired
    public OpenAiTextModel(OpenAiClient openAi, @Value("${openai.chat.model}") String model,
                           @Value("${openai.import.model:${openai.chat.model}}") String importModel,
                           @Value("${openai.import.calls-at-once:12}") int importCallsAtOnce) {
        this.openAi = openAi;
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
        return openAi.chat(importModel, system, user, maxTokens, timeout, schema);
    }

    @Override
    public String name() {
        return "OpenAI";
    }

    @Override
    public String model() {
        return model;
    }

    @Override
    public boolean configured() {
        return openAi != null && openAi.configured();
    }

    @Override
    public String chat(String system, String user, int maxTokens, Duration timeout, AnswerSchema schema) throws Exception {
        return openAi.chat(model, system, user, maxTokens, timeout, schema);
    }
}
