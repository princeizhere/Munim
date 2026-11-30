package com.server.whatsapp;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Meta's Graph API over plain HTTP (no SDK): JSON bodies, {@code Authorization: Bearer <token>}.
 * Shapes are Meta's (docs/research_notes/WhatsApp Cloud API implementation plan). Errors are logged
 * with Meta's code and words and the path without its query, never with a token, the app secret
 * or Embedded Signup's code.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class GraphClient implements WhatsAppGateway {

    private static final Duration TIMEOUT = Duration.ofSeconds(25);
    private static final int MAX_IMAGE = 2 * 1024 * 1024;
    private static final Set<String> LOCAL_HOSTS = Set.of("127.0.0.1", "localhost", "::1", "[::1]");
    private static final String NUMBER_FIELDS =
            "id,display_phone_number,verified_name,quality_rating,status,name_status,platform_type,whatsapp_business_manager_messaging_limit";
    private static final String NUMBER_FIELDS_BASIC = "id,display_phone_number,verified_name,quality_rating";

    private final WhatsAppSettings settings;
    private final ObjectMapper objectMapper;
    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(8))
            .followRedirects(HttpClient.Redirect.NORMAL)
            .build();

    // ──────────────────────────────────────────────────────── onboarding ──

    @Override
    public String exchangeCode(String code) {
        String query = "client_id=" + enc(settings.rawAppId()) + "&client_secret=" + enc(settings.appSecret()) + "&code=" + enc(code);
        String body = send("GET", "/oauth/access_token", query, null, null, null, false);
        // Meta's page says the answer is the token itself; the Graph API has always sent JSON.
        String trimmed = body == null ? "" : body.trim();
        if (trimmed.startsWith("{")) {
            String token = read(trimmed).path("access_token").asString("");
            if (!token.isEmpty()) return token;
            throw new WhatsAppException(WhatsAppException.NO_ANSWER, 200, "No access token in Meta's answer", null);
        }
        if (trimmed.isEmpty()) throw new WhatsAppException(WhatsAppException.NO_ANSWER, 200, "No access token in Meta's answer", null);
        return trimmed.replace("\"", "");
    }

    @Override
    public List<String> grantedWabaIds(String token) {
        String query = "input_token=" + enc(token) + "&access_token=" + enc(settings.rawAppId() + "|" + settings.appSecret());
        JsonNode scopes = json("GET", "/debug_token", query, null, null).path("data").path("granular_scopes");
        List<String> ids = new ArrayList<>();
        for (JsonNode s : scopes) {
            if (!"whatsapp_business_management".equals(s.path("scope").asString())) continue;
            for (JsonNode id : s.path("target_ids")) if (!ids.contains(id.asString())) ids.add(id.asString());
        }
        return ids;
    }

    @Override
    public List<PhoneNumber> phoneNumbers(String token, String wabaId) {
        JsonNode data = numberCall(token, "/" + seg(wabaId) + "/phone_numbers").path("data");
        List<PhoneNumber> out = new ArrayList<>();
        for (JsonNode n : data) out.add(number(n));
        return out;
    }

    @Override
    public PhoneNumber phoneNumber(String token, String phoneNumberId) {
        return number(numberCall(token, "/" + seg(phoneNumberId)));
    }

    /** With every field, or (when a field is unknown to this Graph version: error 100) the basic ones. */
    private JsonNode numberCall(String token, String path) {
        try {
            return json("GET", path, "fields=" + enc(NUMBER_FIELDS), token, null);
        } catch (WhatsAppException e) {
            if (e.code() != 100) throw e;
            return json("GET", path, "fields=" + enc(NUMBER_FIELDS_BASIC), token, null);
        }
    }

    private static PhoneNumber number(JsonNode n) {
        String limit = text(n, "whatsapp_business_manager_messaging_limit");
        if (limit == null) limit = text(n, "messaging_limit_tier");
        return new PhoneNumber(text(n, "id"), text(n, "display_phone_number"), text(n, "verified_name"),
                text(n, "quality_rating"), text(n, "status"), text(n, "name_status"), limit, text(n, "platform_type"));
    }

    @Override
    public void subscribeApp(String token, String wabaId) {
        json("POST", "/" + seg(wabaId) + "/subscribed_apps", null, token, Map.of());
    }

    @Override
    public void unsubscribeApp(String token, String wabaId) {
        json("DELETE", "/" + seg(wabaId) + "/subscribed_apps", null, token, null);
    }

    @Override
    public void register(String token, String phoneNumberId, String pin) {
        json("POST", "/" + seg(phoneNumberId) + "/register", null, token, Map.of("messaging_product", "whatsapp", "pin", pin));
    }

    @Override
    public void syncBusinessApp(String token, String phoneNumberId, String syncType) {
        json("POST", "/" + seg(phoneNumberId) + "/smb_app_data", null, token,
                Map.of("messaging_product", "whatsapp", "sync_type", syncType));
    }

    // ────────────────────────────────────────────────────────── templates ──

    @Override
    public Template findTemplate(String token, String wabaId, String name, String language) {
        JsonNode data = json("GET", "/" + seg(wabaId) + "/message_templates",
                "name=" + enc(name) + "&fields=" + enc("id,name,status,category,language,rejected_reason"), token, null).path("data");
        for (JsonNode t : data) {
            if (!name.equals(t.path("name").asString())) continue;
            String lang = t.path("language").asString("").replace('-', '_');
            if (language != null && !language.replace('-', '_').equalsIgnoreCase(lang)) continue;
            return new Template(text(t, "id"), text(t, "name"), text(t, "status"), text(t, "category"), text(t, "rejected_reason"));
        }
        return null;
    }

    @Override
    public String uploadSample(String token, byte[] bytes, String fileName, String mimeType) {
        // The upload session is the app's (Meta's test number alone has no app id to make it with).
        if (settings.rawAppId().isEmpty()) {
            throw new WhatsAppException(WhatsAppException.NOT_SET_UP, 0, "WHATSAPP_APP_ID isn't set: the template's sample can't be uploaded", null);
        }
        String query = "file_name=" + enc(fileName) + "&file_length=" + bytes.length + "&file_type=" + enc(mimeType)
                + "&access_token=" + enc(token);
        String session = json("POST", "/" + seg(settings.rawAppId()) + "/uploads", query, null, Map.of()).path("id").asString("");
        if (session.isEmpty()) throw new WhatsAppException(WhatsAppException.NO_ANSWER, 200, "No upload session in Meta's answer", null);
        HttpRequest.Builder req = HttpRequest.newBuilder(URI.create(settings.apiBase() + "/" + session))
                .timeout(TIMEOUT)
                .header("Authorization", "OAuth " + token)
                .header("file_offset", "0")
                .header("Content-Type", "application/octet-stream")
                .POST(HttpRequest.BodyPublishers.ofByteArray(bytes));
        String handle = read(exchange(req, "POST", "/upload:<session>")).path("h").asString("");
        if (handle.isEmpty()) throw new WhatsAppException(WhatsAppException.NO_ANSWER, 200, "No file handle in Meta's answer", null);
        return handle;
    }

    @Override
    public Template createTemplate(String token, String wabaId, TemplateRequest t) {
        List<Map<String, Object>> components = new ArrayList<>();
        components.add(Map.of("type", "HEADER", "format", "DOCUMENT",
                "example", Map.of("header_handle", List.of(t.headerHandle()))));
        components.add(Map.of("type", "BODY", "text", t.body(),
                "example", Map.of("body_text", List.of(t.bodyExamples()))));
        if (t.footer() != null) components.add(Map.of("type", "FOOTER", "text", t.footer()));
        if (t.quickReplies() != null && !t.quickReplies().isEmpty()) {
            components.add(Map.of("type", "BUTTONS", "buttons",
                    t.quickReplies().stream().map(q -> Map.of("type", "QUICK_REPLY", "text", q)).toList()));
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("name", t.name());
        body.put("language", t.language());
        body.put("category", t.category());
        body.put("components", components);
        JsonNode r = json("POST", "/" + seg(wabaId) + "/message_templates", null, token, body);
        return new Template(text(r, "id"), t.name(), text(r, "status"), text(r, "category"), null);
    }

    // ─────────────────────────────────────────────────────────── messages ──

    @Override
    public String uploadMedia(String token, String phoneNumberId, byte[] bytes, String mimeType, String fileName) {
        String boundary = "munim" + Long.toHexString(System.nanoTime()) + Long.toHexString(Double.doubleToLongBits(Math.random()));
        ByteArrayOutputStream out = new ByteArrayOutputStream(bytes.length + 512);
        writePart(out, boundary, "messaging_product", null, null, "whatsapp".getBytes(StandardCharsets.UTF_8));
        writePart(out, boundary, "type", null, null, mimeType.getBytes(StandardCharsets.UTF_8));
        writePart(out, boundary, "file", fileName, mimeType, bytes);
        out.writeBytes(("--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8));
        String path = "/" + seg(phoneNumberId) + "/media";
        HttpRequest.Builder req = HttpRequest.newBuilder(URI.create(settings.apiBase() + path))
                .timeout(TIMEOUT)
                .header("Authorization", "Bearer " + token)
                .header("Content-Type", "multipart/form-data; boundary=" + boundary)
                .POST(HttpRequest.BodyPublishers.ofByteArray(out.toByteArray()));
        String id = read(exchange(req, "POST", path)).path("id").asString("");
        if (id.isEmpty()) throw new WhatsAppException(131053, 200, "No media id in Meta's answer", null);
        return id;
    }

    private static void writePart(ByteArrayOutputStream out, String boundary, String name, String fileName, String type, byte[] value) {
        StringBuilder head = new StringBuilder("--").append(boundary).append("\r\n")
                .append("Content-Disposition: form-data; name=\"").append(name).append('"');
        if (fileName != null) head.append("; filename=\"").append(fileName.replace("\"", "")).append('"');
        head.append("\r\n");
        if (type != null) head.append("Content-Type: ").append(type).append("\r\n");
        head.append("\r\n");
        out.writeBytes(head.toString().getBytes(StandardCharsets.UTF_8));
        out.writeBytes(value);
        out.writeBytes("\r\n".getBytes(StandardCharsets.UTF_8));
    }

    @Override
    public Sent sendDocument(String token, String phoneNumberId, String to, String mediaId, String fileName, String caption,
                             String reference) {
        Map<String, Object> document = new LinkedHashMap<>();
        document.put("id", mediaId);
        document.put("filename", fileName);
        if (caption != null) document.put("caption", caption);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("messaging_product", "whatsapp");
        body.put("recipient_type", "individual");
        body.put("to", to);
        body.put("type", "document");
        body.put("document", document);
        if (reference != null) body.put("biz_opaque_callback_data", reference);
        return sent(json("POST", "/" + seg(phoneNumberId) + "/messages", null, token, body));
    }

    @Override
    public Sent sendTemplate(String token, String phoneNumberId, String to, String template, String language,
                             String mediaId, String fileName, List<String> bodyValues, String reference) {
        Map<String, Object> document = new LinkedHashMap<>();
        document.put("id", mediaId);
        document.put("filename", fileName);
        List<Map<String, Object>> components = List.of(
                Map.of("type", "header", "parameters", List.of(Map.of("type", "document", "document", document))),
                Map.of("type", "body", "parameters", bodyValues.stream().map(v -> Map.of("type", "text", "text", v)).toList()));
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("messaging_product", "whatsapp");
        body.put("recipient_type", "individual");
        body.put("to", to);
        body.put("type", "template");
        body.put("template", Map.of("name", template, "language", Map.of("code", language), "components", components));
        if (reference != null) body.put("biz_opaque_callback_data", reference);
        return sent(json("POST", "/" + seg(phoneNumberId) + "/messages", null, token, body));
    }

    @Override
    public Sent sendText(String token, String phoneNumberId, String to, String text) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("messaging_product", "whatsapp");
        body.put("recipient_type", "individual");
        body.put("to", to);
        body.put("type", "text");
        body.put("text", Map.of("preview_url", false, "body", text));
        return sent(json("POST", "/" + seg(phoneNumberId) + "/messages", null, token, body));
    }

    /** Meta's answer to a message. Without its id, Meta may still have sent it: uncertain, never sent again on its own. */
    private static Sent sent(JsonNode r) {
        String id = r.path("messages").path(0).path("id").asString("");
        if (id.isEmpty()) throw new WhatsAppException(WhatsAppException.NO_ANSWER, 200, "No message id in Meta's answer", null, true);
        return new Sent(id, r.path("contacts").path(0).path("wa_id").asString(null));
    }

    // ───────────────────────────────────────────────────────────── QR code ──

    @Override
    public Qr createQr(String token, String phoneNumberId, String prefilledMessage) {
        JsonNode r = json("POST", "/" + seg(phoneNumberId) + "/message_qrdls", null, token,
                Map.of("prefilled_message", prefilledMessage, "generate_qr_image", "PNG"));
        return new Qr(text(r, "code"), text(r, "deep_link_url"), text(r, "qr_image_url"));
    }

    @Override
    public void deleteQr(String token, String phoneNumberId, String code) {
        json("DELETE", "/" + seg(phoneNumberId) + "/message_qrdls/" + seg(code), null, token, null);
    }

    @Override
    public byte[] downloadImage(String url) {
        URI uri;
        try {
            uri = URI.create(url);
        } catch (IllegalArgumentException e) {
            throw new WhatsAppException(WhatsAppException.NO_ANSWER, 0, "Bad image address", null);
        }
        boolean local = "http".equals(uri.getScheme()) && uri.getHost() != null && LOCAL_HOSTS.contains(uri.getHost())
                && !settings.realApi();
        if (!"https".equals(uri.getScheme()) && !local) throw new WhatsAppException(WhatsAppException.NO_ANSWER, 0, "Only https images are fetched", null);
        try {
            HttpResponse<byte[]> res = http.send(HttpRequest.newBuilder(uri).timeout(TIMEOUT).GET().build(),
                    HttpResponse.BodyHandlers.ofByteArray());
            if (res.statusCode() / 100 != 2 || res.body() == null || res.body().length == 0 || res.body().length > MAX_IMAGE) {
                throw new WhatsAppException(WhatsAppException.NO_ANSWER, res.statusCode(), "The QR code's image couldn't be fetched", null);
            }
            return res.body();
        } catch (IOException e) {
            throw new WhatsAppException("The QR code's image couldn't be fetched", e, false);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new WhatsAppException("Interrupted", e, false);
        }
    }

    // ───────────────────────────────────────────────────────────── helpers ──

    private JsonNode json(String method, String path, String query, String token, Object body) {
        return read(send(method, path, query, token, body, null, true));
    }

    private String send(String method, String path, String query, String token, Object body, String contentType, boolean bearer) {
        try {
            HttpRequest.Builder req = HttpRequest.newBuilder(URI.create(settings.apiBase() + path + (query != null ? "?" + query : "")))
                    .timeout(TIMEOUT)
                    .header("Accept", "application/json");
            if (token != null && bearer) req.header("Authorization", "Bearer " + token);
            if (body != null) {
                req.header("Content-Type", contentType != null ? contentType : "application/json")
                        .method(method, HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(body)));
            } else {
                req.method(method, HttpRequest.BodyPublishers.noBody());
            }
            return exchange(req, method, path);
        } catch (JacksonException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * Sends the request; a non-2xx answer becomes a {@link WhatsAppException} with Meta's code and
     * words. An answer without Meta's code (an HTML 502/503/504 page from Meta's edge, a body that
     * isn't Meta's JSON) is {@link WhatsAppException#NO_ANSWER}, never code 0 (an auth failure), so
     * a short outage is tried again later and pauses nothing. It's uncertain when Meta may have done
     * the call anyway (a 5xx), as is a lost answer once the request went (not a refused connection).
     */
    private String exchange(HttpRequest.Builder req, String method, String path) {
        if (!settings.enabled()) throw new WhatsAppException(WhatsAppException.NOT_SET_UP, 0, "WhatsApp isn't set up", null);
        try {
            HttpResponse<String> res = http.send(req.build(), HttpResponse.BodyHandlers.ofString());
            if (res.statusCode() / 100 == 2) return res.body();
            JsonNode err = res.body() == null || res.body().isBlank() ? objectMapper.createObjectNode() : readQuietly(res.body()).path("error");
            JsonNode given = err.path("code");
            boolean coded = given.isIntegralNumber() || (given.isString() && given.asString().matches("\\d{1,9}"));
            int code = coded ? given.asInt() : WhatsAppException.NO_ANSWER;
            String message = err.path("error_user_msg").asString(err.path("message").asString("HTTP " + res.statusCode()));
            String details = err.path("error_data").path("details").asString(null);
            log.warn("[WhatsApp] {} {} refused ({}, code {}): {}{}", method, path, res.statusCode(), coded ? code : "none", cut(message, 300),
                    details != null ? " · " + cut(details, 300) : "");
            throw new WhatsAppException(code, res.statusCode(), message, details, !coded && res.statusCode() >= 500);
        } catch (IOException e) {
            // Never connected: the request didn't reach Meta. Anything later (a timeout waiting for the
            // answer, a dropped connection) may have reached it.
            boolean reached = !(e instanceof java.net.ConnectException) && !(e instanceof java.net.http.HttpConnectTimeoutException);
            log.warn("[WhatsApp] {} {} didn't answer: {}", method, path, e.getMessage());
            throw new WhatsAppException("WhatsApp didn't answer", e, reached);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new WhatsAppException("Interrupted", e, true);
        }
    }

    /** A 2xx answer: one that can't be read means Meta did the call but Munim can't tell what it said (uncertain). */
    private JsonNode read(String body) {
        try {
            return body == null || body.isBlank() ? objectMapper.createObjectNode() : objectMapper.readTree(body);
        } catch (JacksonException e) {
            throw new WhatsAppException(WhatsAppException.NO_ANSWER, 200, "Meta's answer couldn't be read", null, true);
        }
    }

    private JsonNode readQuietly(String body) {
        try {
            return objectMapper.readTree(body);
        } catch (JacksonException e) {
            return objectMapper.createObjectNode();
        }
    }

    private static String text(JsonNode n, String field) {
        JsonNode v = n.path(field);
        return v.isMissingNode() || v.isNull() ? null : v.asString();
    }

    private static String enc(String v) {
        return URLEncoder.encode(v == null ? "" : v, StandardCharsets.UTF_8);
    }

    /** One path segment: ids are digits, and anything else is encoded so it can't change the path. */
    private static String seg(String v) {
        return URLEncoder.encode(v == null ? "" : v, StandardCharsets.UTF_8).replace("+", "%20");
    }

    private static String cut(String s, int max) {
        return s == null || s.length() <= max ? s : s.substring(0, max) + "…";
    }
}
