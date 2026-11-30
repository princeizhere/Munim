package com.server.ai;

import java.util.Locale;

/**
 * Whose models the server calls. {@code app.ai.provider} (env AI_PROVIDER) names one for every AI
 * job; each job may name its own ({@link AiJob}, owner 15 Nov 2026): voice (speech-to-text and the
 * spoken order's parser, AI_VOICE_PROVIDER) and documents (photos, PDFs, Excel and CSV imports,
 * AI_DOCUMENTS_PROVIDER). Each job's implementation is picked at startup ({@link
 * ConditionalOnAiProvider}); a job never goes to the other provider, even when its key is set.
 * Each job's model is its own setting ({@link AiSetupLog} says which at startup).
 */
public enum AiProvider {
    SARVAM,
    OPENAI;

    public static final String PROPERTY = "app.ai.provider";
    /**
     * The old photo-only switch (AI_VISION_PROVIDER), ignored since 3 Nov 2026: photos follow
     * AI_PROVIDER. Read only to warn at startup that it is set and ignored.
     */
    public static final String VISION_PROPERTY = "app.ai.vision-provider";

    /** The provider a setting names: sarvam when unset or blank, in any letter case. Anything else stops startup. */
    public static AiProvider from(String value) {
        return from(value, PROPERTY + " (AI_PROVIDER)");
    }

    /** As above, for the setting named {@code setting} (a job's own: {@link AiJob}). */
    public static AiProvider from(String value, String setting) {
        if (value == null || value.isBlank()) return SARVAM;
        return switch (value.trim().toLowerCase(Locale.ROOT)) {
            case "sarvam" -> SARVAM;
            case "openai" -> OPENAI;
            default -> throw new IllegalStateException(setting + " must be sarvam or openai, not '" + value.trim() + "'");
        };
    }

    /** "sarvam", "openai": as the setting and the usage log ({@code [AI] provider=...}) write it. */
    public String id() {
        return name().toLowerCase(Locale.ROOT);
    }
}
