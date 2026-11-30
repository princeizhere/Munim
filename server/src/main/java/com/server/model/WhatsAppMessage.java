package com.server.model;

import jakarta.persistence.*;
import lombok.*;
import org.hibernate.annotations.DynamicUpdate;

import java.time.Instant;

/**
 * One bill sent (or being sent) on WhatsApp from the firm's number, with what Meta said about it:
 * sent, delivered, read or failed (status webhooks), and what Meta charged it as (pricing).
 * <p>
 * A bill is sent automatically at most once: data.sql's uk_whatsapp_messages_auto allows one
 * automatic row per bill that hasn't failed. Sending by hand (the bill's "Send on WhatsApp") adds
 * a row each time. Bills can be deleted, so {@code billId} is no foreign key: the row stays as
 * the record of what was sent.
 */
@Entity
@DynamicUpdate
@Table(name = "whatsapp_messages")
@Getter @Setter
@NoArgsConstructor @AllArgsConstructor
@Builder
public class WhatsAppMessage {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "shop_id", nullable = false)
    private Long shopId;

    @Column(name = "bill_id", nullable = false)
    private Long billId;

    @Column(name = "customer_id")
    private Long customerId;

    /** The firm's number it went from (Meta's phone number id). */
    @Column(name = "phone_number_id", length = 40)
    private String phoneNumberId;

    /** The customer's number, "+91XXXXXXXXXX". */
    @Column(name = "to_number", length = 20)
    private String toNumber;

    /** Sent on its own when the bill was saved, or when the customer messaged (true), or by hand (false). */
    @Column(name = "auto", nullable = false)
    private boolean auto;

    @Enumerated(EnumType.STRING)
    @Column(name = "trigger_kind", length = 20, nullable = false)
    private Trigger trigger;

    /** DOCUMENT (free-form, inside the 24-hour window) or TEMPLATE (the bill template). Null until decided. */
    @Enumerated(EnumType.STRING)
    @Column(length = 20)
    private Kind kind;

    @Enumerated(EnumType.STRING)
    @Column(length = 20, nullable = false)
    private Status status;

    /** Meta's message id (wamid...), which its status webhooks name. */
    @Column(name = "wa_message_id", length = 200, unique = true)
    private String waMessageId;

    @Column(name = "error_code")
    private Integer errorCode;

    /** Why it failed, in plain words ({@code WhatsAppErrors#plain}). */
    @Column(name = "error_text", length = 400)
    private String errorText;

    /** Meta's own words, for the Munim team. */
    @Column(name = "error_detail", length = 400)
    private String errorDetail;

    @Column(name = "attempts", nullable = false)
    @Builder.Default
    private int attempts = 0;

    @Column(name = "next_attempt_at")
    private Instant nextAttemptAt;

    /** From the status webhook's pricing: utility, service, marketing... */
    @Column(name = "pricing_category", length = 40)
    private String pricingCategory;

    /** regular (charged), free_customer_service (within the number's 1,000 free a month), free_entry_point. */
    @Column(name = "pricing_type", length = 40)
    private String pricingType;

    @Column(name = "billable")
    private Boolean billable;

    /** Who sent it by hand (null when automatic). */
    @Column(name = "requested_by")
    private Long requestedBy;

    @Column(name = "requested_by_name", length = 150)
    private String requestedByName;

    @Column(name = "requested_by_role", length = 30)
    private String requestedByRole;

    @Column(name = "created_at", nullable = false)
    @Builder.Default
    private Instant createdAt = Instant.now();

    @Column(name = "sent_at")
    private Instant sentAt;

    @Column(name = "delivered_at")
    private Instant deliveredAt;

    @Column(name = "read_at")
    private Instant readAt;

    @Column(name = "failed_at")
    private Instant failedAt;

    @Column(name = "updated_at")
    @Builder.Default
    private Instant updatedAt = Instant.now();

    @PreUpdate
    protected void onUpdate() {
        updatedAt = Instant.now();
    }

    /** SAVE: the bill was just saved. REPLY: the customer messaged the firm (e.g. scanned the bill's QR). MANUAL: by hand. */
    public enum Trigger { SAVE, REPLY, MANUAL }

    public enum Kind { DOCUMENT, TEMPLATE }

    /**
     * QUEUED: waiting to go (or to be tried again at {@code nextAttemptAt}). SENDING: being sent now.
     * SENT: WhatsApp took it. Then DELIVERED and READ from the status webhooks, or FAILED.
     */
    public enum Status {
        QUEUED(0), SENDING(0), SENT(1), DELIVERED(2), READ(3), FAILED(0);

        private final int rank;

        Status(int rank) {
            this.rank = rank;
        }

        /** sent < delivered < read: a late "sent" never undoes "read". */
        public int rank() {
            return rank;
        }
    }
}
