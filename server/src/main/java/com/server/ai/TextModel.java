package com.server.ai;

import java.time.Duration;

/**
 * A chat model held to a JSON schema, for text understanding outside the voice parser: the
 * universal import's text read (VisionDocuments#readText). The one in use is the documents job's provider (AI_DOCUMENTS_PROVIDER, else AI_PROVIDER)'s
 * ({@link ConditionalOnAiProvider}), with that provider's chat model (OPENAI_CHAT_MODEL,
 * SARVAM_CHAT_MODEL).
 */
public interface TextModel {

    /** "OpenAI", "Sarvam". */
    String name();

    /** The model it calls. */
    String model();

    /** Whether it can be called now: the provider's key is set. */
    boolean configured();

    /**
     * One answer to {@code user} under {@code system}, held to {@code schema} and unwrapped as the
     * schema says. Throws when the provider fails or, after one more try, still answers off-schema.
     */
    String chat(String system, String user, int maxTokens, Duration timeout, AnswerSchema schema) throws Exception;

    /** The model the universal import's text read calls (OPENAI_IMPORT_MODEL, SARVAM_IMPORT_MODEL). */
    default String importModel() {
        return model();
    }

    /** As {@link #chat}, with {@link #importModel()}: a text file read into a target's fields (VisionDocuments#readText). */
    default String importChat(String system, String user, int maxTokens, Duration timeout, AnswerSchema schema) throws Exception {
        return chat(system, user, maxTokens, timeout, schema);
    }

    /** How many import text calls this provider takes side by side, all reads together; 0: app.import.text.calls-at-once. */
    default int importCallsAtOnce() {
        return 0;
    }
}
