package com.server.repository;

import com.server.model.Shop;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
public interface ShopRepository extends JpaRepository<Shop, Long> {

    /** Row lock on the shop — serialises one-off per-shop setup such as creating its default warehouse. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT s FROM Shop s WHERE s.id = :id")
    Optional<Shop> findByIdForUpdate(@Param("id") Long id);

    /** Only the firm's status, without loading (or locking) the firm. */
    @Query("SELECT s.status FROM Shop s WHERE s.id = :id")
    Optional<Shop.Status> findStatusById(@Param("id") Long id);

    /**
     * Sets only the logo (MediaService). A direct update, so a suspension or any other
     * change saved while the logo was uploading is never overwritten.
     */
    @Modifying(flushAutomatically = true)
    @Query("UPDATE Shop s SET s.logoUrl = :url WHERE s.id = :id")
    int updateLogoUrl(@Param("id") Long id, @Param("url") String url);

    /** A firm only if the caller owns it — every owner-facing lookup goes through this. */
    @Query("SELECT s FROM Shop s WHERE s.id = :id AND s.owner.id = :ownerId")
    Optional<Shop> findByIdAndOwnerId(@Param("id") Long id, @Param("ownerId") Long ownerId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT s FROM Shop s WHERE s.id = :id AND s.owner.id = :ownerId")
    Optional<Shop> findByIdAndOwnerIdForUpdate(@Param("id") Long id, @Param("ownerId") Long ownerId);

    @Query("SELECT s FROM Shop s WHERE s.owner.id = :ownerId AND s.status <> 'CLOSED' ORDER BY s.id")
    List<Shop> findOpenListByOwnerId(@Param("ownerId") Long ownerId);

    /** These firms with their owners: a page of the admin's Merchants list. */
    @Query("SELECT s FROM Shop s LEFT JOIN FETCH s.owner WHERE s.id IN :ids")
    List<Shop> findWithOwnerByIdIn(@Param("ids") java.util.Collection<Long> ids);

    long countByOwnerIdAndStatusNot(Long ownerId, Shop.Status status);

    long countByOwnerIdAndStatus(Long ownerId, Shop.Status status);

    // Web addresses (SubdomainService, SubdomainLookup).

    Optional<Shop> findBySubdomain(String subdomain);

    boolean existsBySubdomain(String subdomain);

    boolean existsBySubdomainAndIdNot(String subdomain, Long id);
}
