package com.server.model;

import jakarta.persistence.*;
import lombok.*;

import java.time.Instant;

/**
 * A STOP to a firm's WhatsApp number, kept by the number it came from ({@code waNumber}, "91" and
 * the 10 digits, as WhatsApp sends it), as well as on the customers who had that number then
 * ({@link Customer#getWhatsappStoppedAt}). So it also covers a customer added, or given that
 * number, later. START removes it. One row per firm and number (data.sql).
 */
@Entity
@Table(name = "whatsapp_opt_outs")
@Getter @Setter
@NoArgsConstructor @AllArgsConstructor
@Builder
public class WhatsAppOptOut {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "shop_id", nullable = false)
    private Long shopId;

    @Column(name = "wa_number", nullable = false, length = 20)
    private String waNumber;

    @Column(name = "stopped_at", nullable = false)
    private Instant stoppedAt;

    /** {@code stoppedAt} is when the STOP was written; false: a row kept before 4 Nov 2026, by when it came. */
    @Column(name = "message_time", nullable = false)
    private boolean messageTime;
}
