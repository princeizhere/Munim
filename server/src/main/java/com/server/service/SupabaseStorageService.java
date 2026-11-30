package com.server.service;

import com.server.exception.BadRequestException;
import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;

/**
 * Thin client for Supabase Storage (REST API), used for shop logos and profile
 * photos. Files go in one public-read bucket; only the server can write, using
 * the service-role key, which never reaches the browser.
 *
 * <p>Configuration (env): {@code SUPABASE_SERVICE_ROLE_KEY} (required),
 * {@code SUPABASE_URL} (optional — derived from {@code SUPABASE_DB_USER}, e.g.
 * {@code munim_app.<ref>} → {@code https://<ref>.supabase.co}) and
 * {@code SUPABASE_STORAGE_BUCKET} (default {@code munim-media}). Images uploaded before the
 * rename to Munim stay in {@code vyapaar-media} and keep their URLs; they're still removed
 * from there when replaced.
 */
@Slf4j
@Service
public class SupabaseStorageService {

    /** Max stored image size. The browser downsizes before upload, so real files are far smaller. */
    public static final int MAX_BYTES = 2 * 1024 * 1024;

    @Value("${supabase.url:}")
    private String configuredUrl;

    @Value("${spring.datasource.username:}")
    private String dbUser;

    @Value("${supabase.service-role-key:}")
    private String serviceKey;

    @Value("${supabase.storage.bucket:munim-media}")
    private String bucket;

    /** Where images went before the rename to Munim (25 Oct 2026). Never written to again. */
    private static final String LEGACY_BUCKET = "vyapaar-media";

    private String baseUrl;

    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();

    @PostConstruct
    void init() {
        if (configuredUrl != null && !configuredUrl.isBlank()) {
            baseUrl = configuredUrl.replaceAll("/+$", "");
        } else if (dbUser != null && dbUser.indexOf('.') > 0 && dbUser.indexOf('.') < dbUser.length() - 1) {
            // A Supabase pooler login is "<role>.<project ref>": postgres.<ref>, or the server's own
            // munim_app.<ref> since 3 Nov 2026 (only postgres.<ref> was read before, so uploads went off).
            baseUrl = "https://" + dbUser.substring(dbUser.indexOf('.') + 1) + ".supabase.co";
        }
    }

    public boolean isConfigured() {
        return baseUrl != null && serviceKey != null && !serviceKey.isBlank();
    }

    /** Creates the public bucket on startup if it doesn't exist yet. Never blocks startup. */
    @EventListener(ApplicationReadyEvent.class)
    public void ensureBucket() {
        if (!isConfigured()) {
            log.warn("Supabase Storage not configured ({} missing) — logo and photo uploads are disabled", missing());
            return;
        }
        try {
            HttpResponse<String> get = http.send(request("/storage/v1/bucket/" + bucket).GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            if (get.statusCode() == 200) return;
            String body = "{\"id\":\"" + bucket + "\",\"name\":\"" + bucket + "\",\"public\":true,"
                    + "\"file_size_limit\":" + MAX_BYTES + ","
                    + "\"allowed_mime_types\":[\"image/png\",\"image/jpeg\",\"image/webp\"]}";
            HttpResponse<String> create = http.send(request("/storage/v1/bucket")
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.ofString());
            if (create.statusCode() / 100 == 2) log.info("Created Supabase Storage bucket '{}'", bucket);
            else log.warn("Could not create Supabase Storage bucket '{}': HTTP {} {}", bucket, create.statusCode(), create.body());
        } catch (Exception e) {
            log.warn("Supabase Storage bucket check failed: {}", e.getMessage());
        }
    }

    /** Uploads (or overwrites) an object and returns its public URL. */
    public String upload(String path, byte[] bytes, String contentType) {
        requireConfigured();
        try {
            HttpResponse<String> res = http.send(request("/storage/v1/object/" + bucket + "/" + path)
                    .header("Content-Type", contentType)
                    .header("x-upsert", "true")
                    .header("Cache-Control", "max-age=31536000")
                    .POST(HttpRequest.BodyPublishers.ofByteArray(bytes)).build(), HttpResponse.BodyHandlers.ofString());
            if (res.statusCode() / 100 != 2) {
                log.error("Supabase upload failed: HTTP {} {}", res.statusCode(), res.body());
                throw new BadRequestException("Could not upload the image. Please try again.");
            }
            return publicUrl(path);
        } catch (BadRequestException e) {
            throw e;
        } catch (Exception e) {
            log.error("Supabase upload error", e);
            throw new BadRequestException("Could not upload the image. Please try again.");
        }
    }

    /** Deletes an object we stored earlier, given its public URL. Best effort: failures are only logged. */
    public void deleteByUrl(String url) {
        if (!isConfigured()) return;
        for (String b : bucket.equals(LEGACY_BUCKET) ? List.of(bucket) : List.of(bucket, LEGACY_BUCKET)) {
            String path = pathOf(url, b);
            if (path == null) continue;
            try {
                http.send(request("/storage/v1/object/" + b + "/" + path).DELETE().build(),
                        HttpResponse.BodyHandlers.discarding());
            } catch (Exception e) {
                log.warn("Could not delete old image {}: {}", path, e.getMessage());
            }
            return;
        }
    }

    /**
     * One of our stored images, by its public URL (a firm's logo, for its bill PDF), or null: not one
     * of ours, bigger than {@link #MAX_BYTES}, or storage didn't hand it over within a few seconds.
     * Only our own bucket's addresses are fetched. Never throws.
     */
    public byte[] read(String url) {
        if (pathOf(url, bucket) == null && pathOf(url, LEGACY_BUCKET) == null) return null;
        try {
            HttpResponse<java.io.InputStream> r = http.send(HttpRequest.newBuilder(URI.create(url))
                    .timeout(Duration.ofSeconds(4)).GET().build(), HttpResponse.BodyHandlers.ofInputStream());
            try (java.io.InputStream in = r.body()) {
                if (r.statusCode() != 200) return null;
                byte[] bytes = in.readNBytes(MAX_BYTES + 1);
                return bytes.length > MAX_BYTES ? null : bytes;
            }
        } catch (Exception e) {
            log.warn("Could not read stored image {}: {}", url, e.getMessage());
            return null;
        }
    }

    private String publicUrl(String path) {
        return publicUrl(bucket, path);
    }

    private String publicUrl(String inBucket, String path) {
        return baseUrl + "/storage/v1/object/public/" + inBucket + "/" + path;
    }

    /** The object path inside that bucket of ours, or null if the URL isn't one of its objects. */
    private String pathOf(String url, String inBucket) {
        if (url == null || baseUrl == null) return null;
        String prefix = publicUrl(inBucket, "");
        return url.startsWith(prefix) ? url.substring(prefix.length()) : null;
    }

    private HttpRequest.Builder request(String path) {
        return HttpRequest.newBuilder(URI.create(baseUrl + path))
                .timeout(Duration.ofSeconds(20))
                .header("Authorization", "Bearer " + serviceKey)
                .header("apikey", serviceKey);
    }

    // What's missing goes to the log only: a user never sees the server's settings (owner, 4 Nov 2026).
    private void requireConfigured() {
        if (!isConfigured()) {
            log.error("Photo upload refused: Supabase Storage not configured ({} missing)", missing());
            throw new BadRequestException("Photo upload isn't working right now. Please try again later.");
        }
    }

    /** The setting uploads lack: the key, or else the project's address. */
    private String missing() {
        return serviceKey == null || serviceKey.isBlank() ? "SUPABASE_SERVICE_ROLE_KEY" : "SUPABASE_URL";
    }
}
