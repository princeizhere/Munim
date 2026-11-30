package com.server.model;

import com.server.importing.ImportTarget;
import jakarta.persistence.*;
import lombok.*;

import java.time.Instant;
import java.util.UUID;

/**
 * A file uploaded to the universal import (POST /api/v1/imports/read), kept so the preview and the
 * start can read it again on any server, as import_jobs keeps an import's progress. At most 10 MB
 * (RawDocument.MAX_BYTES, checked before saving), in the uploader's firm only, deleted 30 minutes
 * after upload or when its import starts; at most 2 a firm. Cleared with the firm (FirmClearing).
 */
@Entity
@Table(name = "import_uploads")
@Getter @Setter
@NoArgsConstructor @AllArgsConstructor
@Builder
public class ImportUpload {

    /** Made by the server (UUID.randomUUID()); the client's uploadId, always checked against the firm. */
    @Id
    private UUID id;

    @Column(name = "shop_id", nullable = false)
    private Long shopId;

    /** Who uploaded it. */
    @Column(name = "user_id", nullable = false)
    private Long userId;

    @Enumerated(EnumType.STRING)
    @Column(length = 20, nullable = false)
    private ImportTarget target;

    @Column(name = "file_name", nullable = false)
    private String fileName;

    /** As the browser declared it; a hint only (the bytes decide). */
    @Column(name = "content_type", length = 100)
    private String contentType;

    @Column(name = "bytes", nullable = false)
    private byte[] bytes;

    /** Hex SHA-256 of the bytes (the ai_reads key). */
    @Column(name = "sha256", nullable = false, length = 64)
    private String sha256;

    /**
     * Hex SHA-256 of the file as the owner picked it, sent by the browser before it shrinks a photo
     * (several photos: of their fingerprints, sorted); null from an older client. Kept in
     * import_history when the import runs, to tell the same bill picked again (owner, 3 Nov 2026).
     */
    @Column(name = "file_hash", length = 64)
    private String fileHash;

    @Column(name = "created_at", nullable = false)
    @Builder.Default
    private Instant createdAt = Instant.now();
}
