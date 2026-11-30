package com.server.repository;

import com.server.model.Warehouse;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

public interface WarehouseRepository extends JpaRepository<Warehouse, Long> {
    List<Warehouse> findByShopIdOrderByIsDefaultDescNameAsc(Long shopId);
    Optional<Warehouse> findByIdAndShopId(Long id, Long shopId);

    /** Row lock for switching it off: stock moving in ({@link #isActiveForShare}) waits for it. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT w FROM Warehouse w WHERE w.id = :id AND w.shop.id = :shopId")
    Optional<Warehouse> findByIdAndShopIdForUpdate(@Param("id") Long id, @Param("shopId") Long shopId);

    /**
     * Whether the warehouse is in use, read under a share lock held until the transaction ends:
     * stock moving into it and switching it off (which locks the row) wait for each other.
     */
    @Query(value = "SELECT active FROM warehouses WHERE id = :id FOR SHARE", nativeQuery = true)
    Boolean isActiveForShare(@Param("id") Long id);
    Optional<Warehouse> findFirstByShopIdAndIsDefaultTrue(Long shopId);
    /** The firm's Shop (the counter's loose stock); none until data.sql or first use makes it. */
    Optional<Warehouse> findFirstByShopIdAndIsShopTrue(Long shopId);
    boolean existsByShopIdAndNameIgnoreCase(Long shopId, String name);
}
