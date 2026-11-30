package com.server.repository;

import com.server.model.Supplier;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import java.util.List;
import java.util.Optional;

@Repository
public interface SupplierRepository extends JpaRepository<Supplier, Long> {
    List<Supplier> findByShopId(Long shopId);
    Optional<Supplier> findByIdAndShopId(Long id, Long shopId);
    List<Supplier> findByShopIdAndIdIn(Long shopId, java.util.Collection<Long> ids);

    /**
     * One of the shop's suppliers, row-locked. Anything that changes what is owed to a supplier
     * locks the supplier before its purchases and before products (supplier payments, purchase
     * saves and cancels), so they take turns in one order.
     */
    @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT s FROM Supplier s WHERE s.id = :id AND s.shop.id = :shopId")
    Optional<Supplier> findByIdAndShopIdForUpdate(@Param("id") Long id, @Param("shopId") Long shopId);
}
