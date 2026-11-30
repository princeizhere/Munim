package com.server.service;

import com.server.exception.ResourceNotFoundException;
import com.server.importing.ImportTarget;
import com.server.importing.RawDocument;
import com.server.model.ImportUpload;
import com.server.repository.ImportUploadRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.UUID;

/**
 * The files of the universal import (POST /api/v1/imports/read), kept in {@code import_uploads} so
 * its preview and start read them again on any server, as {@code import_jobs} keeps an import's
 * progress (plan §4 Stage 5):
 * <ul>
 *   <li>at most {@link RawDocument#MAX_BYTES} (10 MB) each, refused before anything is read;</li>
 *   <li>in the uploader's firm only: an id from another firm reads as not found;</li>
 *   <li>at most {@link #PER_FIRM} (2) a firm: a third replaces the oldest;</li>
 *   <li>gone {@link #KEEP} (30 minutes) after upload (410 then), when its import starts, and swept
 *       every few minutes and when the server starts.</li>
 * </ul>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ImportUploads {

    /** How long an upload is kept for its preview and start. */
    public static final Duration KEEP = Duration.ofMinutes(30);
    /** Uploads a firm keeps at once: the newest. */
    public static final int PER_FIRM = 2;

    private final ImportUploadRepository repository;
    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;

    /** A refused file over 10 MB (413), as the multipart limit refuses one. */
    public static void checkSize(long bytes) {
        if (bytes > RawDocument.MAX_BYTES) {
            throw new ResponseStatusException(HttpStatus.CONTENT_TOO_LARGE, "Files up to 10 MB can be imported.");
        }
    }

    /**
     * Keeps a file for the firm, as its newest upload: the firm's oldest beyond {@link #PER_FIRM}, and
     * its expired ones, go in the same transaction.
     */
    public ImportUpload keep(Long shopId, Long userId, ImportTarget target, String fileName, String contentType, byte[] bytes) {
        return keep(shopId, userId, target, fileName, contentType, bytes, null);
    }

    /** As {@link #keep(Long, Long, ImportTarget, String, String, byte[])}, with the picked file's fingerprint (ImportUpload#fileHash). */
    public ImportUpload keep(Long shopId, Long userId, ImportTarget target, String fileName, String contentType, byte[] bytes,
                             String fileHash) {
        checkSize(bytes.length);
        ImportUpload upload = ImportUpload.builder()
                .id(UUID.randomUUID())
                .shopId(shopId)
                .userId(userId)
                .target(target)
                .fileName(fileName == null || fileName.isBlank() ? "upload" : cut(fileName, 255))
                .contentType(contentType == null ? null : cut(contentType, 100))
                .bytes(bytes)
                .sha256(sha256(bytes))
                .fileHash(fileHash != null && fileHash.matches("[0-9a-fA-F]{64}") ? fileHash.toLowerCase(java.util.Locale.ROOT) : null)
                .createdAt(Instant.now())
                .build();
        return tx.execute(s -> {
            repository.saveAndFlush(upload);
            jdbc.update("""
                    DELETE FROM import_uploads WHERE shop_id = ? AND (created_at < ? OR id NOT IN (
                        SELECT id FROM import_uploads WHERE shop_id = ? ORDER BY created_at DESC, id LIMIT ?))""",
                    shopId, java.sql.Timestamp.from(Instant.now().minus(KEEP)), shopId, PER_FIRM);
            return upload;
        });
    }

    /**
     * The firm's upload {@code id}: 404 when there's none (never kept, another firm's, replaced by a
     * newer one, or swept), 410 when it's older than {@link #KEEP} (and it's deleted then).
     */
    public ImportUpload get(Long shopId, UUID id) {
        ImportUpload upload = tx.execute(s -> repository.findByIdAndShopId(id, shopId).orElse(null));
        if (upload == null) {
            throw new ResourceNotFoundException("This file isn't kept any more. Choose it again to import it.");
        }
        if (upload.getCreatedAt().isBefore(Instant.now().minus(KEEP))) {
            delete(id);
            throw new ResponseStatusException(HttpStatus.GONE,
                    "This file was chosen more than 30 minutes ago and isn't kept any more. Choose it again to import it.");
        }
        return upload;
    }

    /** The upload, to be imported into another list from now on (its preview and start read it for that). */
    public ImportUpload retarget(ImportUpload upload, ImportTarget target) {
        jdbc.update("UPDATE import_uploads SET target = ? WHERE id = ?", target.name(), upload.getId());
        upload.setTarget(target);
        return upload;
    }

    /**
     * Takes the upload for its import: true for the one start that deletes it, false when another
     * start already has (a double tap or a retry), so a file's import never runs twice.
     */
    public boolean claim(UUID id) {
        return jdbc.update("DELETE FROM import_uploads WHERE id = ?", id) == 1;
    }

    /** Forgets an upload (its import has started). */
    public void delete(UUID id) {
        try {
            jdbc.update("DELETE FROM import_uploads WHERE id = ?", id);
        } catch (RuntimeException e) {
            log.warn("Import upload {} not deleted: {}", id, e.toString());
        }
    }

    /** When the server starts, and every few minutes: uploads older than {@link #KEEP} go. */
    @EventListener(ApplicationReadyEvent.class)
    public void onStart() {
        sweep();
    }

    @Scheduled(fixedDelayString = "${app.imports.upload-sweep-ms:300000}",
            initialDelayString = "${app.imports.upload-sweep-initial-ms:300000}")
    public void sweep() {
        try {
            int gone = jdbc.update("DELETE FROM import_uploads WHERE created_at < ?",
                    java.sql.Timestamp.from(Instant.now().minus(KEEP)));
            if (gone > 0) log.info("Import uploads swept: {}", gone);
        } catch (RuntimeException e) {
            log.warn("Import uploads not swept: {}", e.toString());
        }
    }

    private static String cut(String s, int max) {
        return s.length() <= max ? s : s.substring(0, max);
    }

    /** Hex SHA-256 of the bytes (the {@code ai_reads} key). */
    static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
