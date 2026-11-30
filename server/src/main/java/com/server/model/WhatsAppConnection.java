package com.server.model;

import jakarta.persistence.*;
import lombok.*;
import org.hibernate.annotations.DynamicUpdate;

import java.time.Instant;

/**
 * A firm's own WhatsApp number, connected through Meta's Embedded Signup (Munim is a Tech
 * Provider), or Meta's test number in test mode. One row per firm; disconnecting keeps the row
 * (status DISCONNECTED, token wiped) so the bills' WhatsApp history still names the number.
 * <p>
 * The business token and the two-step PIN are encrypted at rest (AES-GCM, WHATSAPP_TOKEN_KEY,
 * {@code WhatsAppSettings#encrypt}); the test number's token stays in the environment and is never
 * stored. A number is connected to one firm at a time (data.sql: uk_whatsapp_connections_number).
 */
@Entity
@DynamicUpdate
@Table(name = "whatsapp_connections")
@Getter @Setter
@NoArgsConstructor @AllArgsConstructor
@Builder
public class WhatsAppConnection {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "shop_id", nullable = false, unique = true)
    private Long shopId;

    @Enumerated(EnumType.STRING)
    @Column(length = 10, nullable = false)
    private Mode mode;

    @Enumerated(EnumType.STRING)
    @Column(length = 20, nullable = false)
    private Status status;

    @Column(name = "waba_id", length = 40)
    private String wabaId;

    @Column(name = "phone_number_id", length = 40)
    private String phoneNumberId;

    @Column(name = "business_id", length = 40)
    private String businessId;

    @Column(name = "display_number", length = 30)
    private String displayNumber;

    @Column(name = "verified_name", length = 200)
    private String verifiedName;

    /** GREEN, YELLOW, RED or UNKNOWN (Meta's). */
    @Column(name = "quality_rating", length = 20)
    private String qualityRating;

    /** CONNECTED, PENDING, FLAGGED... (Meta's number status). */
    @Column(name = "number_status", length = 30)
    private String numberStatus;

    /** The display name's review: APPROVED, PENDING_REVIEW, DECLINED... */
    @Column(name = "name_status", length = 40)
    private String nameStatus;

    /** Meta's messaging limit: TIER_250, TIER_2K, TIER_10K, TIER_100K, TIER_UNLIMITED. */
    @Column(name = "limit_tier", length = 30)
    private String limitTier;

    /** The number stays on the WhatsApp Business app too (coexistence). */
    @Column(name = "coexistence")
    @Builder.Default
    private Boolean coexistence = false;

    @Column(name = "token_enc", columnDefinition = "TEXT")
    private String tokenEnc;

    @Column(name = "pin_enc", columnDefinition = "TEXT")
    private String pinEnc;

    @Column(name = "template_name", length = 100)
    private String templateName;

    @Column(name = "template_language", length = 10)
    private String templateLanguage;

    @Column(name = "template_id", length = 40)
    private String templateId;

    /** APPROVED, PENDING, REJECTED, PAUSED, DISABLED... or NOT_CREATED when Munim couldn't create it. */
    @Column(name = "template_status", length = 30)
    private String templateStatus;

    /** The category Meta gave it: UTILITY, or MARKETING when Meta decided so (costlier). */
    @Column(name = "template_category", length = 30)
    private String templateCategory;

    /** Why it was rejected or couldn't be created, in plain words. */
    @Column(name = "template_reason", length = 300)
    private String templateReason;

    @Column(name = "qr_code", length = 40)
    private String qrCode;

    /** The "Send my bills" short link, e.g. https://wa.me/message/4O4YGZEG3RIVE1, shown in Settings → WhatsApp (not printed on bills). */
    @Column(name = "qr_link", length = 200)
    private String qrLink;

    /** The QR code's PNG (downloaded once from Meta's CDN, so Settings never depends on it). */
    @Column(name = "qr_image")
    private byte[] qrImage;

    /** Send each bill when it's saved (to every customer with a mobile who hasn't replied STOP). On by default once connected. */
    @Column(name = "auto_send")
    @Builder.Default
    private Boolean autoSend = true;

    /** Nothing is sent before this (an account-level refusal: payment, quality, a revoked token). */
    @Column(name = "paused_until")
    private Instant pausedUntil;

    @Column(name = "paused_reason", length = 400)
    private String pausedReason;

    /**
     * The pause holds back only the bill template (business-started messages: a payment method,
     * the quality or messaging limit), not PDFs sent inside a customer's 24-hour window.
     */
    @Column(name = "paused_templates_only")
    private Boolean pausedTemplatesOnly;

    /** What the owner must fix, in plain words (e.g. "WhatsApp disconnected your number: reconnect"). */
    @Column(name = "problem", length = 400)
    private String problem;

    @Column(name = "connected_at")
    private Instant connectedAt;

    @Column(name = "connected_by")
    private Long connectedBy;

    @Column(name = "checked_at")
    private Instant checkedAt;

    @Column(name = "updated_at")
    @Builder.Default
    private Instant updatedAt = Instant.now();

    @PreUpdate
    protected void onUpdate() {
        updatedAt = Instant.now();
    }

    public boolean isConnected() {
        return status == Status.CONNECTED;
    }

    /** LIVE: the firm's own number. TEST: Meta's test number from the app dashboard. */
    public enum Mode { LIVE, TEST }

    /** NEEDS_RECONNECT: still the firm's, but WhatsApp or Meta cut it off; nothing is sent. */
    public enum Status { CONNECTED, NEEDS_RECONNECT, DISCONNECTED }
}
