package com.server.model;

import jakarta.persistence.*;
import lombok.*;
import java.time.Instant;

/**
 * A person (not the owner) who may open a firm, with their role in it.
 * Removing access deletes the row; switching a person off for every firm is
 * {@code users.is_active}.
 */
@Entity
@Table(name = "shop_members",
        uniqueConstraints = @UniqueConstraint(name = "uk_shop_members_shop_user", columnNames = {"shop_id", "user_id"}))
@Getter @Setter
@NoArgsConstructor @AllArgsConstructor
@Builder
public class ShopMember {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "shop_id", nullable = false)
    private Shop shop;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "user_id", nullable = false)
    private User user;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private FirmRole role;

    /** With {@link FirmRole#CUSTOM}: which of the owner's own roles; null otherwise. */
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "custom_role_id", foreignKey = @ForeignKey(name = "fk_shop_members_custom_role"))
    private StaffRole customRole;

    @Column(name = "created_at", nullable = false, updatable = false)
    @Builder.Default
    private Instant createdAt = Instant.now();

    @Column(name = "created_by")
    private Long createdBy;
}
