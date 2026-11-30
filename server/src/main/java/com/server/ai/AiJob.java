package com.server.ai;

import org.springframework.core.env.PropertyResolver;

/**
 * The two AI jobs, each with its own provider (owner, 15 Nov 2026: Sarvam for speech, OpenAI for
 * photos and PDFs, switched by config only). A job's setting, when set, names its provider; when
 * empty, {@code app.ai.provider} (AI_PROVIDER) does, as before. A job never goes to the other
 * provider: with its provider's key missing, it is off with a clear message.
 */
public enum AiJob {
    /** Speech-to-text (live and recorded clips) and understanding the spoken order. AI_VOICE_PROVIDER. */
    VOICE("app.ai.voice-provider", "AI_VOICE_PROVIDER"),
    /** Bill, dues and import photos, scanned and text PDFs, Excel and CSV imports. AI_DOCUMENTS_PROVIDER. */
    DOCUMENTS("app.ai.documents-provider", "AI_DOCUMENTS_PROVIDER");

    private final String property;
    private final String env;

    AiJob(String property, String env) {
        this.property = property;
        this.env = env;
    }

    public String property() {
        return property;
    }

    /** The provider this job uses under {@code settings}: its own setting, else AI_PROVIDER's. */
    public AiProvider provider(PropertyResolver settings) {
        String own = settings.getProperty(property);
        if (own != null && !own.isBlank()) return AiProvider.from(own, property + " (" + env + ")");
        return AiProvider.from(settings.getProperty(AiProvider.PROPERTY));
    }
}
