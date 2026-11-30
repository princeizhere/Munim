package com.server.model;

import jakarta.persistence.*;
import lombok.*;
import java.time.Instant;

/**
 * One entry in the activity log: who did what, in which firm, when, and (for a change)
 * what each field was before and after. Written by {@code ActivityService} in the same
 * transaction as the change, so a change that rolls back leaves no entry.
 * <p>
 * {@code user} is empty for someone who isn't signed in (an online catalogue order);
 * {@code shop} is empty for the Munim team's actions that belong to no firm (a plan).
 * {@code actorName} and {@code actorRole} are kept as they were at the time, so the
 * entry still reads right after the person is renamed, moved or removed.
 */
@Entity
@Table(name = "audit_log")
@Getter @Setter
@NoArgsConstructor @AllArgsConstructor
@Builder
public class AuditLog {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "user_id")
    private User user;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "shop_id")
    private Shop shop;

    @Column(name = "actor_name", length = 150)
    private String actorName;

    /** OWNER, MANAGER, CASHIER, ..., ADMIN (the Munim team) or CUSTOMER (online catalogue). */
    @Column(name = "actor_role", length = 30)
    private String actorRole;

    /** {@link ActivityArea} name. */
    @Column(length = 20)
    private String area;

    /** {@link ActivityAction} name. */
    @Column(nullable = false, length = 50)
    private String action;

    @Column(name = "entity_type", nullable = false, length = 30)
    private String entityType;

    @Column(name = "entity_id")
    private Long entityId;

    /** One line saying what it was about: "B-2026-0012 · Ram Traders · Rs 5,000". */
    @Column(columnDefinition = "TEXT")
    private String details;

    /** JSON list of {field, from, to}: what changed, what was created, or what was deleted. */
    @Column(columnDefinition = "TEXT")
    private String changes;

    /**
     * JSON: a full copy of a record whose page still shows it once it's gone. Only a deleted
     * bill has one (its {@code BILL_DELETED} entry, since 29 Oct 2026: {@code DeletedBillCopy});
     * null for every other entry.
     */
    @Column(columnDefinition = "TEXT")
    private String snapshot;

    @Column(name = "performed_at", updatable = false)
    @Builder.Default
    private Instant performedAt = Instant.now();

    @PrePersist
    protected void onCreate() {
        if (performedAt == null) performedAt = Instant.now();
    }
}
