package com.server.ai;

/**
 * Reads a photo with a vision model: bills (BillPhotoReader), dues registers (DuesPhotoReader) and
 * the universal import's photos and scanned PDFs (VisionDocuments). The one in use is the documents job's provider (AI_DOCUMENTS_PROVIDER, else AI_PROVIDER)'s
 * ({@link ConditionalOnAiProvider}): OpenAiVisionModel or Sarvam's (BillImageParserService).
 */
public interface VisionModel {

    /**
     * What the photo features answer when the provider's key isn't set: nothing about the server's
     * setup (owner, 4 Nov 2026; the startup log says which key, AiSetupLog).
     */
    String NOT_SET_UP = "Reading photos isn't working right now. Please try again later.";

    /** The provider's name, for messages ("Sarvam", "OpenAI"). */
    String name();

    /** Whether it can read photos now: the provider's key is set (and, for Sarvam, sarvam.vision.enabled). */
    boolean configured();

    /** How it reads them, for the startup log ("gpt-6.1-terra, reasoning effort low"); empty for nothing to add. */
    default String setting() {
        return "";
    }

    /**
     * Sends one image with {@code prompt} as the system prompt and {@code instruction} as the
     * user's text, and returns the model's answer: a JSON array, as {@code schema} describes it,
     * with any markdown fence taken off (the whole object for a schema that {@link
     * AnswerSchema#keepsObject() keeps it}). Both providers are held to {@code schema} (structured
     * outputs) and the answer unwrapped as the schema says.
     */
    String read(byte[] image, String contentType, String prompt, String instruction, int tokens,
                AnswerSchema schema) throws Exception;
}
