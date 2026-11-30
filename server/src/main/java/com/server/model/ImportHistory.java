package com.server.model;

import com.server.importing.ImportTarget;
import jakarta.persistence.*;
import lombok.*;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;

/**
 * An import that ran (owner, 3 Nov 2026: a bill imported twice should say so before it's imported
 * again): the file's fingerprints and, for a bill, what its header read. Looked up when a file is read
 * (ImportHistoryService), never shown as a list. Kept for good, a row per import; cleared with the firm
 * (FirmClearing).
 */
@Entity
@Table(name = "import_history")
@Getter @Setter
@NoArgsConstructor @AllArgsConstructor
@Builder
public class ImportHistory {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "shop_id", nullable = false)
    private Long shopId;

    /** Who imported it. */
    @Column(name = "user_id", nullable = false)
    private Long userId;

    @Enumerated(EnumType.STRING)
    @Column(length = 20, nullable = false)
    private ImportTarget target;

    @Column(name = "file_name", nullable = false)
    private String fileName;

    /**
     * Hex SHA-256 of the file as picked, before the browser shrinks a photo (several photos: of their
     * fingerprints, sorted); null from an older client.
     */
    @Column(name = "file_hash", length = 64)
    private String fileHash;

    /** Hex SHA-256 of the bytes the server kept (import_uploads.sha256). */
    @Column(name = "content_hash", nullable = false, length = 64)
    private String contentHash;

    /** A bill's supplier, number, date and total as read from its header; null when not read. */
    @Column(name = "supplier", length = 150)
    private String supplier;

    @Column(name = "invoice_number", length = 64)
    private String invoiceNumber;

    @Column(name = "bill_date")
    private LocalDate billDate;

    @Column(name = "bill_total", precision = 12, scale = 2)
    private BigDecimal billTotal;

    @Column(name = "imported_at", nullable = false)
    @Builder.Default
    private Instant importedAt = Instant.now();
}
