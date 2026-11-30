package com.server.model;

import jakarta.persistence.*;
import lombok.*;

import java.time.Instant;

/**
 * Someone who messaged a firm's WhatsApp number, by the firm's number (Meta's phone number id)
 * and theirs: the last time they wrote, which opens WhatsApp's 24-hour customer service window
 * (Meta has no API for it). A STOP is kept on the customer ({@link Customer#getWhatsappStoppedAt})
 * and on the number ({@link WhatsAppOptOut}).
 * <p>
 * {@code waId} is their number as WhatsApp gives it ("919876543210"). A customer using a WhatsApp
 * username may come with no number, only Meta's business-scoped user id ({@code userId},
 * e.g. "IN.13491208655302741918"); {@code contactKey} is the number when there is one, else "u:" and
 * that id (unique per firm number, data.sql).
 */
@Entity
@Table(name = "whatsapp_contacts")
@Getter @Setter
@NoArgsConstructor @AllArgsConstructor
@Builder
public class WhatsAppContact {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "shop_id", nullable = false)
    private Long shopId;

    @Column(name = "phone_number_id", nullable = false, length = 40)
    private String phoneNumberId;

    @Column(name = "contact_key", nullable = false, length = 160)
    private String contactKey;

    @Column(name = "wa_id", length = 20)
    private String waId;

    @Column(name = "user_id", length = 160)
    private String userId;

    @Column(name = "profile_name", length = 150)
    private String profileName;

    @Column(name = "last_inbound_at")
    private Instant lastInboundAt;

    @Column(name = "last_text", length = 200)
    private String lastText;

    @Column(name = "created_at")
    @Builder.Default
    private Instant createdAt = Instant.now();
}
