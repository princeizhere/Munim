package com.server.model;

import jakarta.persistence.*;
import lombok.*;
import org.hibernate.annotations.DynamicUpdate;
import java.math.BigDecimal;
import java.time.Instant;

/** Saves write only the columns that changed, so a form save never undoes a WhatsApp STOP written meanwhile. */
@Entity
@DynamicUpdate
@Table(name = "customers")
@Getter @Setter
@NoArgsConstructor @AllArgsConstructor
@Builder
public class Customer {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, length = 150)
    private String name;

    @Column(length = 15)
    private String phone;

    @Column(length = 100)
    private String city;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "shop_id", nullable = false)
    private Shop shop;

    @Column(name = "total_due", precision = 12, scale = 2)
    @Builder.Default
    private BigDecimal totalDue = BigDecimal.ZERO;

    @Column(columnDefinition = "TEXT")
    private String notes;

    /** The firm's own columns' values (FirmColumnsService): a JSON object, column key to value. */
    @Column(columnDefinition = "text")
    private String extra;

    @Column(name = "created_at", updatable = false)
    @Builder.Default
    private Instant createdAt = Instant.now();

    /**
     * When the customer replied STOP to the firm's WhatsApp number (or tapped the bill template's
     * Stop button): no bills go to them from it until they reply START or "Send my bills", which
     * clears it. Null: bills go (every customer with a 10-digit mobile gets them; there's no opt-in,
     * owner 30 Oct 2026).
     */
    @Column(name = "whatsapp_stopped_at")
    private Instant whatsappStoppedAt;

    /**
     * {@code whatsappStoppedAt} is when the STOP was written (its message time), so a START written
     * before it doesn't undo it; false: a STOP kept before 4 Nov 2026, by when it came (any START undoes it).
     */
    @Column(name = "whatsapp_stop_message_time", nullable = false)
    private boolean whatsappStopMessageTime;

    /** Meta's business-scoped user id, for a customer whose WhatsApp hides their number (usernames, 2026). */
    @Column(name = "whatsapp_user_id", length = 160)
    private String whatsappUserId;

    @PrePersist
    protected void onCreate() {
        if (createdAt == null) createdAt = Instant.now();
    }
}
