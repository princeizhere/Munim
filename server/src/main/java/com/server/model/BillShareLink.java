package com.server.model;

import jakarta.persistence.*;
import lombok.*;

import java.time.Instant;

/**
 * A link a customer can open to see one bill and download its PDF, sent on WhatsApp.
 * Only the SHA-256 of the link's random token is kept, so the database never holds a working
 * link. It works until {@code expiresAt}, and only while the bill and its firm exist.
 */
@Entity
@Table(name = "bill_share_links")
@Getter @Setter
@NoArgsConstructor @AllArgsConstructor
@Builder
public class BillShareLink {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "token_hash", nullable = false, unique = true, length = 64)
    private String tokenHash;

    @Column(name = "bill_id", nullable = false)
    private Long billId;

    @Column(name = "shop_id", nullable = false)
    private Long shopId;

    @Column(name = "created_by")
    private Long createdBy;

    @Column(name = "created_at", nullable = false)
    @Builder.Default
    private Instant createdAt = Instant.now();

    @Column(name = "expires_at", nullable = false)
    private Instant expiresAt;
}
