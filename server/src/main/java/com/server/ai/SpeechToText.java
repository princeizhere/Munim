package com.server.ai;

/** Speech-to-text for one recorded clip (POST /api/v1/voice/transcribe-and-parse). */
public interface SpeechToText {

    /**
     * What was said in {@code audio}, sent to the provider as {@code filename} (its extension from
     * the clip's bytes, util/FileBytes): Roman letters from Sarvam, often Devanagari from OpenAI (the
     * parser puts that in English letters, util/Hinglish). Throws when the service can't be used or fails.
     */
    String transcribe(byte[] audio, String filename);
}
