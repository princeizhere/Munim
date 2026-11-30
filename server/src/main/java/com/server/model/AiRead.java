package com.server.model;

import com.server.importing.ImportTarget;
import jakarta.persistence.*;
import lombok.*;

import java.time.Instant;

/**
 * A model's answer kept so the same question is never paid for twice (universal import): a vision
 * read of a photo or scanned PDF, by the firm, the file's SHA-256, the target and the prompt version,
 * for 7 days; or an LLM column mapping, by heading signature and target, with no firm (shop_id null:
 * headings only, never cell values). Cleared with the firm.
 */
@Entity
@Table(name = "ai_reads", uniqueConstraints = @UniqueConstraint(
        name = "uk_ai_reads_shop_sha256_target_prompt", columnNames = {"shop_id", "sha256", "target", "prompt_version"}))
@Getter @Setter
@NoArgsConstructor @AllArgsConstructor
@Builder
public class AiRead {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    /** The firm whose file was read; null for a global mapping answer. */
    @Column(name = "shop_id")
    private Long shopId;

    /** Hex SHA-256 of the file's bytes (vision), or the heading signature (mapping). */
    @Column(name = "sha256", nullable = false, length = 64)
    private String sha256;

    @Enumerated(EnumType.STRING)
    @Column(length = 20, nullable = false)
    private ImportTarget target;

    /** The prompt and its version, e.g. "import-products-photo@1": a new prompt misses the cache. */
    @Column(name = "prompt_version", nullable = false, length = 40)
    private String promptVersion;

    /** The model's answer (JSON), as it came. */
    @Column(name = "answer", nullable = false, columnDefinition = "TEXT")
    private String answer;

    @Column(name = "created_at", nullable = false)
    @Builder.Default
    private Instant createdAt = Instant.now();
}
