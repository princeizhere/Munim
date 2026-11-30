package com.server.ai;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** OpenAiClient against a local fake of OpenAI's API: request shape, key, answers, errors, timeouts. No network. */
class OpenAiClientTest {

    private static final String KEY = "test-only-key-0000";
    private final ObjectMapper json = new ObjectMapper();
    private FakeOpenAi api;

    @BeforeEach
    void start() throws Exception {
        api = new FakeOpenAi();
    }

    @AfterEach
    void stop() {
        api.close();
    }

    private OpenAiClient client(String key, String effort) {
        return new OpenAiClient(key, api.baseUrl(), effort);
    }

    @Test
    void chatSendsModelPromptAndKey_andReturnsTheAnswer() throws Exception {
        api.response = FakeOpenAi.chatAnswer("[{\"product\":\"Aata\",\"quantity\":2.5,\"price\":null}]");

        String answer = client(KEY, "none").chat("gpt-6-luna", "SYSTEM PROMPT", "dhai kilo aata", 512, Duration.ofSeconds(5));

        assertThat(answer).isEqualTo("[{\"product\":\"Aata\",\"quantity\":2.5,\"price\":null}]");
        assertThat(api.requests).hasSize(1);
        FakeOpenAi.Request r = api.requests.get(0);
        assertThat(r.method()).isEqualTo("POST");
        assertThat(r.path()).isEqualTo("/v1/chat/completions");
        assertThat(r.header("Authorization")).isEqualTo("Bearer " + KEY);
        assertThat(r.header("Content-Type")).startsWith("application/json");
        JsonNode body = json.readTree(r.text());
        assertThat(body.path("model").asString()).isEqualTo("gpt-6-luna");
        assertThat(body.path("max_completion_tokens").asInt()).isEqualTo(512);
        assertThat(body.has("max_tokens")).as("reasoning models take max_completion_tokens").isFalse();
        assertThat(body.has("temperature")).as("reasoning models refuse a set temperature").isFalse();
        assertThat(body.path("reasoning_effort").asString()).isEqualTo("none");
        assertThat(body.path("messages")).hasSize(2);
        assertThat(body.path("messages").path(0).path("role").asString()).isEqualTo("system");
        assertThat(body.path("messages").path(0).path("content").asString()).isEqualTo("SYSTEM PROMPT");
        assertThat(body.path("messages").path(1).path("role").asString()).isEqualTo("user");
        assertThat(body.path("messages").path(1).path("content").asString()).isEqualTo("dhai kilo aata");
    }

    @Test
    void anEmptyReasoningEffortIsLeftOut() throws Exception {
        api.response = FakeOpenAi.chatAnswer("[]");
        client(KEY, " ").chat("gpt-6-luna", "s", "u", 10, Duration.ofSeconds(5));
        assertThat(json.readTree(api.requests.get(0).text()).has("reasoning_effort")).isFalse();
    }

    @Test
    void anErrorStatusFails_withoutOpenAisMessageOrTheKey() {
        api.status = 401;
        api.response = "{\"error\":{\"message\":\"Incorrect API key provided: " + KEY + "\","
                + "\"type\":\"invalid_request_error\",\"code\":\"invalid_api_key\"}}";

        assertThatThrownBy(() -> client(KEY, "none").chat("gpt-6-luna", "s", "u", 10, Duration.ofSeconds(5)))
                .isInstanceOf(RuntimeException.class)
                .hasMessage("OpenAI API returned 401");
    }

    @Test
    void aSlowAnswerTimesOut() {
        api.delayMs = 2000;
        assertThatThrownBy(() -> client(KEY, "none").chat("gpt-6-luna", "s", "u", 10, Duration.ofMillis(300)))
                .isInstanceOf(HttpTimeoutException.class);
    }

    @Test
    void withoutAKeyNothingIsSent() {
        assertThat(client("", "none").configured()).isFalse();
        assertThat(client("  ", "none").configured()).isFalse();
        assertThat(client(null, "none").configured()).isFalse();
        assertThatThrownBy(() -> client("", "none").chat("m", "s", "u", 10, Duration.ofSeconds(5)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("OpenAI API key not configured");
        assertThatThrownBy(() -> client("", "none").transcribe(new byte[]{1}, "a.webm", "m", "p", List.of()))
                .isInstanceOf(IllegalStateException.class);
        assertThat(api.requests).isEmpty();
    }

    @Test
    void transcribeUploadsTheClipWithModelPromptAndLanguages() {
        api.response = "{\"text\":\"do kilo aata aur ek maggi\",\"languages\":[{\"code\":\"hi\"}]}";

        String text = client(KEY, "none").transcribe(new byte[]{1, 2, 3, 4}, "clip.webm", "gpt-transcribe",
                OpenAiClient.TRANSCRIBE_PROMPT, List.of("hi", "en"));

        assertThat(text).isEqualTo("do kilo aata aur ek maggi");
        FakeOpenAi.Request r = api.requests.get(0);
        assertThat(r.method()).isEqualTo("POST");
        assertThat(r.path()).isEqualTo("/v1/audio/transcriptions");
        assertThat(r.header("Authorization")).isEqualTo("Bearer " + KEY);
        assertThat(r.header("Content-Type")).startsWith("multipart/form-data");
        String body = new String(r.body(), StandardCharsets.UTF_8);
        assertThat(body).contains("name=\"file\"; filename=\"clip.webm\"")
                .contains("name=\"model\"").contains("gpt-transcribe")
                .contains("name=\"prompt\"").contains("Roman (English) letters")
                .contains("name=\"languages[]\"");
        assertThat(body.split("name=\"languages\\[]\"", -1)).hasSize(3); // hi and en
    }

    @Test
    void aTranscriptionErrorFails() {
        api.status = 400;
        api.response = "{\"error\":{\"message\":\"bad\",\"type\":\"invalid_request_error\",\"code\":null}}";
        assertThatThrownBy(() -> client(KEY, "none").transcribe(new byte[]{1}, "a.webm", "gpt-transcribe", "p", List.of()))
                .isInstanceOf(RuntimeException.class)
                .hasMessage("OpenAI API returned 400");
    }

    @Test
    void theRealtimeAddressFollowsTheBaseUrl() {
        assertThat(new OpenAiClient(KEY, "https://api.openai.com/v1", "").realtimeUrl())
                .hasToString("wss://api.openai.com/v1/realtime?intent=transcription");
        assertThat(new OpenAiClient(KEY, "", "").realtimeUrl())
                .hasToString("wss://api.openai.com/v1/realtime?intent=transcription");
        assertThat(new OpenAiClient(KEY, "http://127.0.0.1:9/v1/", "").realtimeUrl())
                .hasToString("ws://127.0.0.1:9/v1/realtime?intent=transcription");
        assertThat(new OpenAiClient(KEY, "", "").authorization()).containsEntry("Authorization", "Bearer " + KEY).hasSize(1);
    }

    @Test
    void fencesAndListsAreRead() {
        assertThat(OpenAiClient.stripFence("```json\n[1]\n```")).isEqualTo("[1]");
        assertThat(OpenAiClient.stripFence("  [1] ")).isEqualTo("[1]");
        assertThat(OpenAiClient.stripFence(null)).isEmpty();
        assertThat(OpenAiClient.list(" hi, en ,,")).containsExactly("hi", "en");
        assertThat(OpenAiClient.list("")).isEmpty();
    }
}
