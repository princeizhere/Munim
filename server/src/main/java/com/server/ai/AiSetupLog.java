package com.server.ai;

import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * Says at startup, one line per AI job, which provider and model does it (AI_VOICE_PROVIDER and
 * AI_DOCUMENTS_PROVIDER, else AI_PROVIDER: {@link AiJob}); warns, per job, when that provider's key
 * is missing (the job is then off, never sent to the other provider), and when the old
 * AI_VISION_PROVIDER is still set (ignored).
 */
@Component
@Slf4j
class AiSetupLog {

    /** One job as the log says it. */
    record Job(String name, String model, boolean configured, String notSetUp) {}

    private final Environment settings;

    AiSetupLog(Environment settings) {
        this.settings = settings;
    }

    @PostConstruct
    void announce() {
        AiProvider voice = AiJob.VOICE.provider(settings);
        AiProvider documents = AiJob.DOCUMENTS.provider(settings);
        String old = settings.getProperty(AiProvider.VISION_PROPERTY);
        if (old != null && !old.isBlank()) {
            log.warn("[AI] AI_VISION_PROVIDER={} is ignored: photos follow AI_DOCUMENTS_PROVIDER (else AI_PROVIDER), now {}",
                    old.trim(), documents.id());
        }
        // Voice: speech-to-text and the spoken order's parser; documents: their text and their pictures.
        List<Job> v = jobs(voice, settings);
        List<Job> d = jobs(documents, settings);
        say(v.get(0), voice);
        say(new Job("Voice order parser", v.get(1).model(), v.get(1).configured(), v.get(1).notSetUp()), voice);
        say(new Job("Documents: text (PDFs, Excel, CSV, column mapping)", d.get(1).model(), d.get(1).configured(), d.get(1).notSetUp()),
                documents);
        say(d.get(2), documents);
    }

    private static void say(Job job, AiProvider provider) {
        if (job.configured()) {
            log.info("[AI] {}: provider={} model={}", job.name(), provider.id(), job.model());
        } else {
            log.warn("[AI] {}: provider={} model={} is off, its key isn't set. {}", job.name(), provider.id(), job.model(), job.notSetUp());
        }
    }

    /** The three jobs under {@code provider}, with the models the settings name. */
    static List<Job> jobs(AiProvider provider, Environment settings) {
        if (provider == AiProvider.OPENAI) {
            boolean key = set(settings.getProperty("openai.api.key"));
            String notSetUp = "OpenAI API key not configured (OPENAI_API_KEY).";
            return List.of(
                    new Job("Speech-to-text", model(settings, "openai.transcribe.model")
                            + " (live), " + model(settings, "openai.transcribe.file-model") + " (clips)", key, notSetUp),
                    new Job("Text (voice parser, column mapping)", model(settings, "openai.chat.model"), key, notSetUp),
                    new Job("Vision (bill, dues, import photos, scanned PDFs)", model(settings, "openai.vision.model")
                            + ", reasoning effort " + settings.getProperty("openai.vision.reasoning-effort", "low")
                            + ", detail " + settings.getProperty("openai.vision.detail", "high"),
                            key, VisionModel.NOT_SET_UP + " (OPENAI_API_KEY)."));
        }
        boolean key = set(settings.getProperty("sarvam.api.key"));
        boolean vision = !"false".equalsIgnoreCase(settings.getProperty("sarvam.vision.enabled", "true").trim());
        String notSetUp = "Sarvam API key not configured (SARVAM_API_KEY).";
        return List.of(
                new Job("Speech-to-text", model(settings, "sarvam.stt.model") + " (live and clips)", key, notSetUp),
                new Job("Text (voice parser, column mapping)", model(settings, "sarvam.llm.model"), key, notSetUp),
                new Job("Vision (bill, dues, import photos, scanned PDFs)", model(settings, "sarvam.vision.model"),
                        key && vision, VisionModel.NOT_SET_UP + (vision ? " (SARVAM_API_KEY)." : " (sarvam.vision.enabled=false).")));
    }

    /** A model's setting as the config file (application.properties) or its env override names it: no name is written here. */
    private static String model(Environment settings, String key) {
        String value = settings.getProperty(key);
        return value == null || value.isBlank() ? "(" + key + " not set)" : value;
    }

    private static boolean set(String value) {
        return value != null && !value.isBlank();
    }
}
