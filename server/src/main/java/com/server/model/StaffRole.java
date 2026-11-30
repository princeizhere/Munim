package com.server.model;

import jakarta.persistence.*;
import lombok.*;

import java.time.Instant;

/**
 * One of an owner's own roles (owner, 16 Nov 2026): a name ("Delivery Boy") and the permissions the
 * owner ticked, given to people like the built-in roles ({@link FirmRole#CUSTOM} on the membership).
 * It belongs to the owner's account, so all their firms share it. {@code permissions}: Permission
 * names, comma-separated (only those RolePermissions#CUSTOM_ALLOWED lists count).
 */
@Entity
@Table(name = "staff_roles",
        uniqueConstraints = @UniqueConstraint(name = "uk_staff_roles_owner_name", columnNames = {"owner_id", "name"}))
@Getter @Setter
@NoArgsConstructor @AllArgsConstructor
@Builder
public class StaffRole {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    /** The main owner whose firms use it. */
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "owner_id", nullable = false, foreignKey = @ForeignKey(name = "fk_staff_roles_owner"))
    private User owner;

    /** At most 30 characters: the activity log keeps it as the person's role (audit_log.actor_role). */
    @Column(nullable = false, length = 30)
    private String name;

    @Column(nullable = false, columnDefinition = "text")
    private String permissions;

    @Column(name = "created_at", nullable = false, updatable = false)
    @Builder.Default
    private Instant createdAt = Instant.now();

    @Column(name = "created_by")
    private Long createdBy;

    @Column(name = "updated_at", nullable = false)
    @Builder.Default
    private Instant updatedAt = Instant.now();
}
