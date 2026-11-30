package com.server.ai;

import lombok.extern.slf4j.Slf4j;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * One chat completion on Sarvam's OpenAI-compatible endpoint, held to an {@link AnswerSchema}:
 * sent as {@code response_format} {@code json_schema} (strict), which Sarvam's Token Factory models
 * take, and checked here too, as a provider's strict mode isn't taken on trust. An answer that
 * isn't the schema's JSON is asked for once more; a second miss fails, as an error does. Used for
 * Sarvam's photos (BillImageParserService) and the import's text read (SarvamTextModel).
 * Each call logs one usage line ({@code [AI] kind=... provider=sarvam model=... tokens in/out}),
 * never the prompt's or the answer's text.
 */
@Slf4j
public final class SarvamChat {

    /** Words after the JSON are passed over, as AnswerSchema does. */
    private static final ObjectMapper JSON = JsonMapper.builder()
            .disable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .build();

    private SarvamChat() {
    }

    /**
     * Sends {@code system} and {@code user} (text, or typed parts such as an image and text) to
     * {@code model} at {@code url}, and returns the answer: unwrapped to the bare list, or the whole
     * object for a schema that {@link AnswerSchema#keepsObject() keeps it}, any fence taken off.
     */
    public static String chat(HttpClient http, String url, String apiKey, String model, String system, Object user,
                              int maxTokens, Duration timeout, AnswerSchema schema) throws Exception {
        if (apiKey == null || apiKey.isBlank()) throw new IllegalStateException("Sarvam API key not configured");
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", model);
        body.put("max_tokens", maxTokens);
        body.put("temperature", 0.0);
        if (schema != null) body.put("response_format", schema.responseFormat());
        body.put("messages", List.of(
                Map.of("role", "system", "content", schema != null ? system + schema.wrapping() : system),
                Map.of("role", "user", "content", user)));
        String request = JSON.writeValueAsString(body);

        String kind = schema != null ? schema.kind() : "chat";
        for (int attempt = 1; ; attempt++) {
            String content = OpenAiClient.stripFence(send(http, url, apiKey, model, kind, request, timeout));
            if (schema == null || valid(content, schema)) {
                return schema != null ? schema.unwrap(content) : content;
            }
            if (attempt >= 2) {
                log.warn("[AI] kind={} provider=sarvam model={} answer not the schema's JSON twice ({} chars)", kind, model, content.length());
                throw new IllegalStateException("Sarvam's answer wasn't the JSON asked for");
            }
            log.warn("[AI] kind={} provider=sarvam model={} answer not the schema's JSON ({} chars); asking once more", kind, model, content.length());
        }
    }

    /** Whether {@code content} is the schema's JSON: its object (kept whole), or a list readable by {@link AnswerSchema#read}. */
    static boolean valid(String content, AnswerSchema schema) {
        if (content == null || content.isBlank()) return false;
        try {
            if (schema.keepsObject()) {
                JsonNode root = JSON.readTree(content);
                return root != null && root.isObject() && root.path(schema.key()).isArray();
            }
            schema.read(content);
            return true;
        } catch (RuntimeException e) {
            return false;
        }
    }

    private static String send(HttpClient http, String url, String apiKey, String model, String kind, String body,
                               Duration timeout) throws Exception {
        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(url))
                .header("Authorization", "Bearer " + apiKey)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .timeout(timeout)
                .build();
        long started = System.nanoTime();
        HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
        long ms = (System.nanoTime() - started) / 1_000_000;
        if (response.statusCode() != 200) {
            // The status and size only: the answer can echo what the photo or file says.
            log.error("[AI] kind={} provider=sarvam model={} API error {} ({} chars)", kind, model, response.statusCode(),
                    response.body() == null ? 0 : response.body().length());
            throw new RuntimeException("Sarvam API returned " + response.statusCode());
        }
        JsonNode root = JSON.readTree(response.body());
        JsonNode usage = root.path("usage");
        if (usage.isObject()) {
            log.info("[AI] kind={} provider=sarvam model={} tokens in/out {}/{} in {} ms", kind, model,
                    usage.path("prompt_tokens").asLong(0), usage.path("completion_tokens").asLong(0), ms);
        } else {
            log.info("[AI] kind={} provider=sarvam model={} tokens in/out ?/? (no usage given) in {} ms", kind, model, ms);
        }
        JsonNode choice = root.path("choices").path(0);
        if ("length".equals(choice.path("finish_reason").asString())) {
            log.warn("[AI] kind={} provider=sarvam model={} answer cut off", kind, model);
        }
        return choice.path("message").path("content").asString("");
    }
}
