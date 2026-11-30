package com.server.model;

import jakarta.persistence.*;
import lombok.*;

import java.time.Instant;

/**
 * One update from a WhatsApp webhook already handled: Meta sends a batch again until it hears 200,
 * for up to 7 days, so each update is claimed by a key ("in:<wamid>" for a customer's message,
 * "st:<wamid>:<status>" for a status, "tpl:..." / "acct:..." for the rest) in the same transaction
 * as what it changes. A repeat changes nothing.
 */
@Entity
@Table(name = "whatsapp_events")
@Getter @Setter
@NoArgsConstructor @AllArgsConstructor
@Builder
public class WhatsAppEvent {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "event_key", nullable = false, unique = true, length = 300)
    private String eventKey;

    @Column(name = "received_at")
    @Builder.Default
    private Instant receivedAt = Instant.now();
}
