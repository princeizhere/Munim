package com.server.ai;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.util.List;

/** OpenAI's file transcription for one recorded clip; the counterpart of SarvamTranscriptionService. */
@Service
@ConditionalOnAiProvider(value = AiProvider.OPENAI, job = AiJob.VOICE)
@Slf4j
public class OpenAiTranscriptionService implements SpeechToText {

    private final OpenAiClient openAi;
    private final String model;
    private final List<String> languages;

    public OpenAiTranscriptionService(OpenAiClient openAi,
                                      @Value("${openai.transcribe.file-model}") String model,
                                      @Value("${openai.transcribe.languages:hi,en}") String languages) {
        this.openAi = openAi;
        this.model = model;
        this.languages = OpenAiClient.list(languages);
    }

    @Override
    public String transcribe(byte[] audio, String filename) {
        if (!openAi.configured()) {
            throw new IllegalStateException("OpenAI API key not configured. Set OPENAI_API_KEY environment variable.");
        }
        try {
            String transcript = openAi.transcribe(audio, filename, model, OpenAiClient.TRANSCRIBE_PROMPT, languages);
            log.info("[OpenAI-STT] Transcribed {} chars", transcript.length()); // never the words: customers and amounts
            return transcript;
        } catch (Exception e) {
            log.error("[OpenAI-STT] Transcription failed: {}", e.getMessage());
            throw new RuntimeException("Speech transcription failed", e);
        }
    }
}
