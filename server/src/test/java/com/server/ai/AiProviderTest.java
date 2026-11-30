package com.server.ai;

import com.server.exception.BadRequestException;
import com.server.repository.ProductRepository;
import com.server.service.BillImageParserService;
import com.server.service.BillPhotoReader;
import com.server.service.DuesPhotoReader;
import com.server.service.SarvamLlmParserService;
import com.server.service.SarvamTranscriptionService;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.util.ReflectionTestUtils;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

/**
 * The provider switch: sarvam unless set, any letter case, and a clear stop on anything else.
 * It decides all three jobs (speech, text, photos), whatever other key is set; without the chosen
 * provider's key a job is off ("isn't set up"), never sent to the other provider.
 */
class AiProviderTest {

    /**
     * Every implementation of every AI feature, as component scanning offers them. No key unless a
     * test sets one (an OPENAI_API_KEY in the shell would otherwise count as openai.api.key).
     */
    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            // The models are named only in application.properties (15 Nov 2026): read it, as the app does.
            .withInitializer(new org.springframework.boot.test.context.ConfigDataApplicationContextInitializer())
            .withPropertyValues("openai.api.key=", "sarvam.api.key=")
            .withBean(ProductRepository.class, () -> mock(ProductRepository.class))
            .withUserConfiguration(OpenAiClient.class,
                    SarvamSpeechStream.class, OpenAiSpeechStream.class,
                    SarvamTranscriptionService.class, OpenAiTranscriptionService.class,
                    SarvamLlmParserService.class, OpenAiLlmParser.class,
                    BillImageParserService.class, OpenAiVisionModel.class,
                    SarvamTextModel.class, OpenAiTextModel.class);

    @Test
    void unsetOrBlankIsSarvam() {
        assertThat(AiProvider.from(null)).isEqualTo(AiProvider.SARVAM);
        assertThat(AiProvider.from("")).isEqualTo(AiProvider.SARVAM);
        assertThat(AiProvider.from("   ")).isEqualTo(AiProvider.SARVAM);
    }

    @Test
    void anyLetterCase() {
        assertThat(AiProvider.from("sarvam")).isEqualTo(AiProvider.SARVAM);
        assertThat(AiProvider.from("Sarvam")).isEqualTo(AiProvider.SARVAM);
        assertThat(AiProvider.from("openai")).isEqualTo(AiProvider.OPENAI);
        assertThat(AiProvider.from(" OpenAI ")).isEqualTo(AiProvider.OPENAI);
    }

    @Test
    void anythingElseIsRefusedClearly() {
        assertThatThrownBy(() -> AiProvider.from("gemini"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("app.ai.provider (AI_PROVIDER) must be sarvam or openai, not 'gemini'");
        assertThatThrownBy(() -> AiProvider.from("open ai")).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void sarvamByDefault_everyFeature() {
        runner.run(ctx -> {
            assertThat(ctx).hasNotFailed();
            assertThat(ctx.getBean(SpeechStream.class)).isInstanceOf(SarvamSpeechStream.class);
            assertThat(ctx.getBean(SpeechToText.class)).isInstanceOf(SarvamTranscriptionService.class);
            assertThat(ctx.getBean(VoiceLlm.class)).isInstanceOf(SarvamLlmParserService.class);
            assertThat(ctx.getBean(VisionModel.class)).isInstanceOf(BillImageParserService.class);
            assertThat(ctx).doesNotHaveBean(OpenAiSpeechStream.class);
        });
    }

    @Test
    void sarvamWhenNamed() {
        runner.withPropertyValues("app.ai.provider=SARVAM").run(ctx -> {
            assertThat(ctx).hasNotFailed();
            assertThat(ctx.getBean(SpeechStream.class)).isInstanceOf(SarvamSpeechStream.class);
        });
    }

    @Test
    void openAiWhenChosen_everyFeature() {
        runner.withPropertyValues("app.ai.provider=OpenAI").run(ctx -> {
            assertThat(ctx).hasNotFailed();
            assertThat(ctx.getBean(SpeechStream.class)).isInstanceOf(OpenAiSpeechStream.class);
            assertThat(ctx.getBean(SpeechToText.class)).isInstanceOf(OpenAiTranscriptionService.class);
            assertThat(ctx.getBean(VoiceLlm.class)).isInstanceOf(OpenAiLlmParser.class);
            assertThat(ctx.getBean(VisionModel.class)).isInstanceOf(OpenAiVisionModel.class);
            assertThat(ctx).doesNotHaveBean(SarvamSpeechStream.class);
            assertThat(ctx).doesNotHaveBean(SarvamLlmParserService.class);
            assertThat(ctx).doesNotHaveBean(BillImageParserService.class);
            // No key set: the features are off, as with no Sarvam key.
            assertThat(ctx.getBean(SpeechStream.class).configured()).isFalse();
            assertThat(ctx.getBean(VisionModel.class).configured()).isFalse();
        });
    }

    // ─────────────────────────────────────────────── One switch for all three jobs (3 Nov 2026)

    @Test
    void sarvamWithAnOpenAiKey_stillUsesSarvamForEveryJob_photosToo() {
        runner.withPropertyValues("app.ai.provider=sarvam", "sarvam.api.key=sarvam-test", "openai.api.key=openai-test").run(ctx -> {
            assertThat(ctx).hasNotFailed();
            assertThat(ctx.getBean(VisionModel.class)).isInstanceOf(BillImageParserService.class);
            assertThat(ctx.getBean(VisionModel.class).configured()).isTrue();
            assertThat(ctx.getBean(TextModel.class)).isInstanceOf(SarvamTextModel.class);
            assertThat(ctx).doesNotHaveBean(OpenAiVisionModel.class);
            assertThat(ctx).doesNotHaveBean(OpenAiTextModel.class);
            assertThat(ctx.getBean(SpeechStream.class)).isInstanceOf(SarvamSpeechStream.class);
            assertThat(ctx.getBean(SpeechToText.class)).isInstanceOf(SarvamTranscriptionService.class);
            assertThat(ctx.getBean(VoiceLlm.class)).isInstanceOf(SarvamLlmParserService.class);
        });
    }

    @Test
    void openAiWithASarvamKey_usesOpenAiForEveryJob() {
        runner.withPropertyValues("app.ai.provider=openai", "sarvam.api.key=sarvam-test", "openai.api.key=openai-test").run(ctx -> {
            assertThat(ctx).hasNotFailed();
            assertThat(ctx.getBean(VisionModel.class)).isInstanceOf(OpenAiVisionModel.class);
            assertThat(ctx.getBean(TextModel.class)).isInstanceOf(OpenAiTextModel.class);
            assertThat(ctx.getBean(SpeechStream.class)).isInstanceOf(OpenAiSpeechStream.class);
            assertThat(ctx.getBean(SpeechToText.class)).isInstanceOf(OpenAiTranscriptionService.class);
            assertThat(ctx.getBean(VoiceLlm.class)).isInstanceOf(OpenAiLlmParser.class);
            assertThat(ctx).doesNotHaveBean(BillImageParserService.class);
            assertThat(ctx).doesNotHaveBean(SarvamTextModel.class);
        });
    }

    /** Each job's model is a setting in application.properties: Terra for every OpenAI job (owner, 15 Nov 2026). */
    @Test
    void eachJobsModelIsASetting_cheapestByDefault() {
        runner.withPropertyValues("app.ai.provider=openai", "openai.api.key=openai-test").run(ctx -> {
            assertThat(ctx.getBean(VisionModel.class).setting()).isEqualTo("gpt-6.1-terra, reasoning effort low");
            assertThat(ctx.getBean(TextModel.class).model()).isEqualTo("gpt-6.1-terra");
            assertThat(ctx.getBean(OpenAiClient.class).reasoningEffort()).as("voice's own").isEqualTo("none");
        });
        runner.withPropertyValues("app.ai.provider=openai", "openai.api.key=openai-test",
                "openai.vision.model=gpt-6-luna", "openai.chat.model=gpt-6-sol").run(ctx -> {
            assertThat(ctx.getBean(VisionModel.class).setting()).startsWith("gpt-6-luna,");
            assertThat(ctx.getBean(TextModel.class).model()).isEqualTo("gpt-6-sol");
        });
        runner.withPropertyValues("app.ai.provider=sarvam", "sarvam.api.key=sarvam-test").run(ctx -> {
            assertThat(ctx.getBean(VisionModel.class).setting()).isEqualTo("glm5.3-flash");
            assertThat(ReflectionTestUtils.getField(ctx.getBean(VisionModel.class), "apiUrl"))
                    .isEqualTo("https://api.sarvam.ai/v2/chat/completions");
            assertThat(ctx.getBean(TextModel.class).model()).isEqualTo("sarvam-105b-conversations");
            assertThat(((SarvamSpeechStream) ctx.getBean(SpeechStream.class)).url().toString()).contains("model=saaras:v3");
        });
        runner.withPropertyValues("app.ai.provider=sarvam", "sarvam.api.key=sarvam-test",
                "sarvam.vision.model=other-vision", "sarvam.llm.model=other-chat", "sarvam.stt.model=saaras:v4").run(ctx -> {
            assertThat(ctx.getBean(VisionModel.class).setting()).isEqualTo("other-vision");
            assertThat(ctx.getBean(TextModel.class).model()).isEqualTo("other-chat");
            assertThat(((SarvamSpeechStream) ctx.getBean(SpeechStream.class)).url().toString()).contains("model=saaras:v4");
        });
    }

    /** Photos think at low unless OPENAI_VISION_REASONING_EFFORT says otherwise; voice's effort is its own (30 Oct 2026). */
    @Test
    void photosHaveTheirOwnReasoningEffort_lowByDefault() {
        runner.withPropertyValues("app.ai.provider=openai", "openai.api.key=openai-test",
                "openai.vision.reasoning-effort=medium", "openai.reasoning-effort=none").run(ctx -> {
            assertThat(ctx.getBean(VisionModel.class).setting()).isEqualTo("gpt-6.1-terra, reasoning effort medium");
            assertThat(ctx.getBean(OpenAiClient.class).reasoningEffort()).isEqualTo("none");
        });
    }

    @Test
    void sarvamWithoutItsKey_photosArentSetUp_saidClearly_neverOpenAi() {
        runner.withPropertyValues("app.ai.provider=sarvam", "openai.api.key=openai-test").run(ctx -> {
            assertThat(ctx).hasNotFailed();
            VisionModel vision = ctx.getBean(VisionModel.class);
            assertThat(vision).isInstanceOf(BillImageParserService.class);
            assertThat(vision.configured()).isFalse();
            assertThat(ctx.getBean(TextModel.class).configured()).isFalse();
            assertThat(new DuesPhotoReader(vision).available()).isFalse();
            assertThatThrownBy(() -> new BillPhotoReader(vision).parse(
                    new MockMultipartFile("file", "bill.jpg", "image/jpeg", new byte[]{1})))
                    .isInstanceOf(BadRequestException.class)
                    .hasMessage(VisionModel.NOT_SET_UP);
        });
    }

    @Test
    void openAiWithoutItsKey_photosArentSetUp_neverSarvam() {
        runner.withPropertyValues("app.ai.provider=openai", "sarvam.api.key=sarvam-test").run(ctx -> {
            assertThat(ctx).hasNotFailed();
            assertThat(ctx.getBean(VisionModel.class)).isInstanceOf(OpenAiVisionModel.class);
            assertThat(ctx.getBean(VisionModel.class).configured()).isFalse();
            assertThat(ctx.getBean(TextModel.class).configured()).isFalse();
        });
    }

    /** The old AI_VISION_PROVIDER is ignored (only warned about), whatever it says. */
    @Test
    void theOldVisionProviderIsIgnored() {
        runner.withUserConfiguration(AiSetupLog.class)
                .withPropertyValues("app.ai.provider=openai", "app.ai.vision-provider=sarvam",
                        "sarvam.api.key=sarvam-test", "openai.api.key=openai-test").run(ctx -> {
            assertThat(ctx).hasNotFailed();
            assertThat(ctx.getBean(VisionModel.class)).isInstanceOf(OpenAiVisionModel.class);
            assertThat(ctx).doesNotHaveBean(BillImageParserService.class);
        });
        runner.withPropertyValues("app.ai.vision-provider=gpt").run(ctx -> assertThat(ctx).hasNotFailed());
    }

    /**
     * Each job its own provider, by config only (owner, 15 Nov 2026): voice (speech and the spoken
     * order) on Sarvam, documents (photos, PDFs, files) on OpenAI, and back again; an empty job
     * setting follows AI_PROVIDER; a bad one stops startup naming its own setting.
     */
    @Test
    void eachJobHasItsOwnProvider_switchedByConfigOnly() {
        runner.withPropertyValues("app.ai.provider=openai", "app.ai.voice-provider=sarvam", "app.ai.documents-provider=openai",
                "sarvam.api.key=sarvam-test", "openai.api.key=openai-test").run(ctx -> {
            assertThat(ctx).hasNotFailed();
            assertThat(ctx.getBean(SpeechStream.class)).isInstanceOf(SarvamSpeechStream.class);
            assertThat(ctx.getBean(SpeechToText.class)).isInstanceOf(SarvamTranscriptionService.class);
            assertThat(ctx.getBean(VoiceLlm.class)).isInstanceOf(SarvamLlmParserService.class);
            assertThat(ctx.getBean(VisionModel.class)).isInstanceOf(OpenAiVisionModel.class);
            assertThat(ctx.getBean(TextModel.class)).isInstanceOf(OpenAiTextModel.class);
        });
        runner.withPropertyValues("app.ai.provider=sarvam", "app.ai.voice-provider=openai", "app.ai.documents-provider=sarvam",
                "sarvam.api.key=sarvam-test", "openai.api.key=openai-test").run(ctx -> {
            assertThat(ctx).hasNotFailed();
            assertThat(ctx.getBean(SpeechStream.class)).isInstanceOf(OpenAiSpeechStream.class);
            assertThat(ctx.getBean(VoiceLlm.class)).isInstanceOf(OpenAiLlmParser.class);
            assertThat(ctx.getBean(VisionModel.class)).isInstanceOf(BillImageParserService.class);
            assertThat(ctx.getBean(TextModel.class)).isInstanceOf(SarvamTextModel.class);
        });
        // Only one job set: the other follows AI_PROVIDER.
        runner.withPropertyValues("app.ai.provider=openai", "app.ai.voice-provider=sarvam").run(ctx -> {
            assertThat(ctx.getBean(SpeechStream.class)).isInstanceOf(SarvamSpeechStream.class);
            assertThat(ctx.getBean(VisionModel.class)).isInstanceOf(OpenAiVisionModel.class);
        });
        runner.withPropertyValues("app.ai.documents-provider=gemini").run(ctx -> {
            assertThat(ctx).hasFailed();
            Throwable root = ctx.getStartupFailure();
            while (root.getCause() != null) root = root.getCause();
            assertThat(root).hasMessageContaining("AI_DOCUMENTS_PROVIDER").hasMessageContaining("gemini");
        });
    }

    @Test
    void theStartupLogNamesEachJobsProviderAndModel() {
        runner.withUserConfiguration(AiSetupLog.class)
                .withPropertyValues("app.ai.provider=sarvam", "sarvam.api.key=sarvam-test")
                .run(ctx -> {
                    assertThat(ctx).hasNotFailed().hasSingleBean(AiSetupLog.class);
                    var jobs = AiSetupLog.jobs(AiProvider.SARVAM, ctx.getEnvironment());
                    assertThat(jobs).extracting(AiSetupLog.Job::model)
                            .containsExactly("saaras:v3 (live and clips)", "sarvam-105b-conversations", "glm5.3-flash");
                    assertThat(jobs).allMatch(AiSetupLog.Job::configured);
                });
        runner.withPropertyValues("app.ai.provider=openai").run(ctx -> {
            var jobs = AiSetupLog.jobs(AiProvider.OPENAI, ctx.getEnvironment());
            assertThat(jobs).extracting(AiSetupLog.Job::model).containsExactly(
                    "gpt-live-transcribe (live), gpt-transcribe (clips)", "gpt-6.1-terra", "gpt-6.1-terra, reasoning effort low, detail high");
            assertThat(jobs).noneMatch(AiSetupLog.Job::configured);
        });
    }

    @Test
    void anUnknownProviderStopsStartup() {
        runner.withPropertyValues("app.ai.provider=gemini").run(ctx -> {
            assertThat(ctx).hasFailed();
            Throwable root = ctx.getStartupFailure();
            while (root.getCause() != null) root = root.getCause();
            assertThat(root).isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("AI_PROVIDER")
                    .hasMessageContaining("gemini");
        });
    }

    @Test
    void thePhotoReadTimeout_isOneSettingForBothProviders_fiveMinutesByDefault() throws Exception {
        // 14 Nov 2026: a sideways bill timed out at 60 s on Sarvam. One setting, either provider.
        java.util.Properties props = new java.util.Properties();
        try (var in = new org.springframework.core.io.ClassPathResource("application.properties").getInputStream()) {
            props.load(in);
        }
        assertThat(props.getProperty("ai.vision.timeout-seconds")).isEqualTo("${AI_VISION_TIMEOUT_SECONDS:300}");

        runner.withPropertyValues("app.ai.provider=sarvam").run(ctx ->
                assertThat(ctx.getBean(BillImageParserService.class).timeout()).isEqualTo(java.time.Duration.ofMinutes(5)));
        runner.withPropertyValues("app.ai.provider=openai").run(ctx ->
                assertThat(ctx.getBean(OpenAiVisionModel.class).timeout()).isEqualTo(java.time.Duration.ofMinutes(5)));
        runner.withPropertyValues("app.ai.provider=sarvam", "ai.vision.timeout-seconds=240").run(ctx ->
                assertThat(ctx.getBean(BillImageParserService.class).timeout()).isEqualTo(java.time.Duration.ofSeconds(240)));
        runner.withPropertyValues("app.ai.provider=openai", "ai.vision.timeout-seconds=240").run(ctx ->
                assertThat(ctx.getBean(OpenAiVisionModel.class).timeout()).isEqualTo(java.time.Duration.ofSeconds(240)));
    }
}
