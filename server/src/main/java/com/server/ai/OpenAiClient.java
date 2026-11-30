package com.server.ai;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.client.RestTemplate;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Calls to OpenAI's API (app.ai.provider=openai): chat
 * completions for the voice parser and the photo readers (held to a JSON schema), file
 * transcription, and the address of the Realtime transcription socket. The
 * key is env-only (OPENAI_API_KEY) and never logged; neither is OpenAI's error text, which can
 * quote part of it.
 */
@Component
@Slf4j
public class OpenAiClient {

    /**
     * The transcription prompt (live and recorded): Hinglish in Roman letters, as Sarvam's translit
     * mode gives it, never Devanagari; numbers as digits; product names as said, in English
     * letters. Prompting is how OpenAI's transcription models are told the writing system to use.
     * What still comes back in Devanagari is put in English letters before parsing (util/Hinglish).
     */
    public static final String TRANSCRIBE_PROMPT = "A shopkeeper in India dictates a billing order in "
            + "Hinglish (Hindi mixed with English): products, quantities and prices. "
            + "Write the transcript in Roman (English) letters only, never in Devanagari or any other "
            + "script: spell Hindi words as they sound, the way Indians type Hinglish. "
            + "Write numbers and prices as digits (2, 10, 150, 2.5). "
            + "Keep the \"do\" of \"daal do\", \"de do\" or \"hata do\" as a word: there it means give, not 2. "
            + "Write product names as said, in English letters (Maggi, Parle-G, Aashirvaad Atta, Dairy Milk, "
            + "cheeni, haldi). Examples: \"2 kilo aata aur 1 Maggi\", \"2.5 kilo cheeni\", "
            + "\"5 Parle-G 10 wala\", \"Maggi hata do\".";

    private final String apiKey;
    private final String baseUrl;
    private final String reasoningEffort;

    private final HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .build();
    private final RestTemplate restTemplate;
    private final ObjectMapper objectMapper = new ObjectMapper();

    public OpenAiClient(@Value("${openai.api.key:}") String apiKey,
                        @Value("${openai.base-url:https://api.openai.com/v1}") String baseUrl,
                        @Value("${openai.reasoning-effort:none}") String reasoningEffort) {
        this.apiKey = apiKey;
        String base = baseUrl == null || baseUrl.isBlank() ? "https://api.openai.com/v1" : baseUrl.trim();
        this.baseUrl = base.endsWith("/") ? base.substring(0, base.length() - 1) : base;
        this.reasoningEffort = reasoningEffort == null ? "" : reasoningEffort.trim();
        SimpleClientHttpRequestFactory files = new SimpleClientHttpRequestFactory();
        files.setConnectTimeout(Duration.ofSeconds(10));
        files.setReadTimeout(Duration.ofSeconds(60));
        this.restTemplate = new RestTemplate(files);
    }

    public boolean configured() {
        return apiKey != null && !apiKey.isBlank();
    }

    /** The reasoning effort sent with each chat (OPENAI_REASONING_EFFORT; empty: none sent), unless a call names its own. */
    public String reasoningEffort() {
        return reasoningEffort;
    }

    /**
     * One chat completion: a system prompt and one user message ({@code user} is its text, or a
     * list of typed parts such as an image and text). Returns the answer's text as given.
     * {@code max_completion_tokens}, not {@code max_tokens}, and no {@code temperature}: OpenAI's
     * current models are reasoning models, which take the first and refuse a set temperature.
     */
    public String chat(String model, String system, Object user, int maxTokens, Duration timeout) throws Exception {
        return chat(model, system, user, maxTokens, timeout, null);
    }

    /**
     * {@link #chat(String, String, Object, int, Duration)} held to {@code schema} (structured
     * outputs, strict): the prompt is told the wrapping, and the answer comes back as the bare list
     * inside it, as the shared readers take it. A refusal fails, as an error does.
     */
    public String chat(String model, String system, Object user, int maxTokens, Duration timeout,
                       AnswerSchema schema) throws Exception {
        return chat(model, system, user, maxTokens, timeout, schema, null);
    }

    /**
     * {@link #chat(String, String, Object, int, Duration, AnswerSchema)} at its own reasoning
     * effort, sent as {@code reasoning_effort} ("none", "low", "medium"...): photos have theirs
     * (OPENAI_VISION_REASONING_EFFORT). Null: the client's ({@link #reasoningEffort()}); blank: none
     * sent, the model's default.
     */
    public String chat(String model, String system, Object user, int maxTokens, Duration timeout,
                       AnswerSchema schema, String effort) throws Exception {
        requireKey();
        String thinking = effort == null ? reasoningEffort : effort.trim();
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", model);
        body.put("max_completion_tokens", maxTokens);
        if (!thinking.isEmpty()) body.put("reasoning_effort", thinking);
        if (schema != null) body.put("response_format", schema.responseFormat());
        body.put("messages", List.of(
                Map.of("role", "system", "content", schema != null ? system + schema.wrapping() : system),
                Map.of("role", "user", "content", user)));

        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(baseUrl + "/chat/completions"))
                .header("Authorization", "Bearer " + apiKey)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(body)))
                .timeout(timeout)
                .build();

        HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() != 200) {
            log.error("[OpenAI] Chat API error {} ({})", response.statusCode(), errorCode(response.body()));
            throw new RuntimeException("OpenAI API returned " + response.statusCode());
        }
        // { "choices": [{ "message": { "content": "...", "refusal": null }, "finish_reason": "stop" }], "usage": {...} }
        JsonNode answer = objectMapper.readTree(response.body());
        logUsage(schema != null ? schema.kind() : "chat", model, answer.path("usage"));
        JsonNode choice = answer.path("choices").path(0);
        if (choice.path("message").path("refusal").isString()) {
            log.warn("[OpenAI] The model refused to answer");
            throw new RuntimeException("OpenAI refused to answer");
        }
        if ("length".equals(choice.path("finish_reason").asString())) {
            log.warn("[OpenAI] The answer was cut off at {} tokens", maxTokens);
        }
        String content = choice.path("message").path("content").asString("");
        return schema != null ? schema.unwrap(content) : content;
    }

    /**
     * Transcribes one recorded clip (POST /audio/transcriptions). {@code languages} are the
     * expected ones (none: detected).
     */
    public String transcribe(byte[] audio, String filename, String model, String prompt, List<String> languages) {
        requireKey();
        MultiValueMap<String, Object> body = new LinkedMultiValueMap<>();
        body.add("file", new ByteArrayResource(audio) {
            @Override
            public String getFilename() {
                return filename;
            }
        });
        body.add("model", model);
        body.add("prompt", prompt);
        for (String language : languages) body.add("languages[]", language);

        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.MULTIPART_FORM_DATA);
        headers.setBearerAuth(apiKey);
        try {
            ResponseEntity<String> response = restTemplate.exchange(baseUrl + "/audio/transcriptions",
                    HttpMethod.POST, new HttpEntity<>(body, headers), String.class);
            return objectMapper.readTree(response.getBody() == null ? "{}" : response.getBody()).path("text").asString("");
        } catch (RestClientResponseException e) {
            log.error("[OpenAI] Transcription API error {} ({})", e.getStatusCode().value(), errorCode(e.getResponseBodyAsString()));
            throw new RuntimeException("OpenAI API returned " + e.getStatusCode().value());
        } catch (JacksonException e) {
            throw new RuntimeException("Unreadable answer from OpenAI transcription", e);
        }
    }

    /** The Realtime API's transcription-only socket (no model in the address: the session names it). */
    public URI realtimeUrl() {
        String ws = baseUrl.startsWith("https://") ? "wss://" + baseUrl.substring(8)
                : baseUrl.startsWith("http://") ? "ws://" + baseUrl.substring(7) : baseUrl;
        return URI.create(ws + "/realtime?intent=transcription");
    }

    /** The handshake's authorization header. */
    public Map<String, String> authorization() {
        return Map.of("Authorization", "Bearer " + apiKey);
    }

    /** Takes off a markdown fence a model put around its answer despite the prompt. */
    public static String stripFence(String content) {
        String s = content == null ? "" : content.trim();
        if (s.startsWith("```")) {
            s = s.replaceAll("^```\\w*\\n?", "").replaceAll("\\n?```$", "").trim();
        }
        return s;
    }

    /** "1, 2, 3" → [1, 2, 3], blanks dropped. */
    public static List<String> list(String commaSeparated) {
        if (commaSeparated == null) return List.of();
        return Arrays.stream(commaSeparated.split(",")).map(String::trim).filter(s -> !s.isEmpty()).toList();
    }

    private void requireKey() {
        if (!configured()) throw new IllegalStateException("OpenAI API key not configured");
    }

    /**
     * One line per paid chat: what it was for, the model and the tokens in and out (reasoning
     * included in "out", and shown apart), so the real cost per import is known (plan §4, LLM use).
     * Never any of the prompt's or the answer's text.
     */
    static void logUsage(String kind, String model, JsonNode usage) {
        if (usage == null || usage.isMissingNode() || usage.isNull()) {
            log.info("[AI] kind={} provider=openai model={} tokens in/out ?/? (no usage given)", kind, model);
            return;
        }
        long in = usage.path("prompt_tokens").asLong(0), out = usage.path("completion_tokens").asLong(0);
        long reasoning = usage.path("completion_tokens_details").path("reasoning_tokens").asLong(0);
        long cached = usage.path("prompt_tokens_details").path("cached_tokens").asLong(0);
        log.info("[AI] kind={} provider=openai model={} tokens in/out {}/{}{}{}", kind, model, in, out,
                reasoning > 0 ? " (reasoning " + reasoning + ")" : "", cached > 0 ? " (cached in " + cached + ")" : "");
    }

    /** OpenAI's error type and code, never its message (a wrong-key message quotes part of the key). */
    private String errorCode(String body) {
        try {
            JsonNode error = objectMapper.readTree(body == null ? "" : body).path("error");
            return error.path("type").asString("?") + "/" + error.path("code").asString("?");
        } catch (Exception e) {
            return "unreadable body";
        }
    }
}
