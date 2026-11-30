package com.server.repository;

import com.server.model.Purchase;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

@Repository
public interface PurchaseRepository extends JpaRepository<Purchase, Long> {
    /** Newest first; purchases saved in the same instant by id, so paging never skips or repeats one. */
    Page<Purchase> findByShopIdOrderByPurchasedAtDescIdDesc(Long shopId, Pageable pageable);

    /** The filters of {@link #search} (they follow its WHERE shop_id = …). */
    String SEARCH = " AND (:supplierId = 0 OR p.supplier_id = :supplierId)"
            + " AND (:status = '' OR p.status = :status)"
            + " AND (:productId = 0 OR EXISTS (SELECT 1 FROM purchase_items i WHERE i.purchase_id = p.id AND i.product_id = :productId))"
            + " AND (:pattern = '%'"
            + " OR LOWER(COALESCE(p.purchase_number, '')) LIKE :pattern ESCAPE '\\'"
            + " OR LOWER(COALESCE(p.supplier_reference, '')) LIKE :pattern ESCAPE '\\'"
            + " OR EXISTS (SELECT 1 FROM suppliers s WHERE s.id = p.supplier_id AND LOWER(s.name) LIKE :pattern ESCAPE '\\')"
            + " OR EXISTS (SELECT 1 FROM purchase_items i JOIN products pr ON pr.id = i.product_id"
            + " WHERE i.purchase_id = p.id AND LOWER(pr.name) LIKE :pattern ESCAPE '\\'))";

    /**
     * The same order, only purchases from supplier {@code supplierId} (0: any), of {@code status}
     * ("": any), with a line for product {@code productId} (0: any), and whose number, supplier invoice, supplier or a line's
     * product matches {@code pattern} (lower case, LIKE with \ as escape; "%" matches all).
     * Deleted products' names count, as the purchase lists them.
     */
    @Query(value = "SELECT p.* FROM purchases p WHERE p.shop_id = :shopId" + SEARCH + " ORDER BY p.purchased_at DESC, p.id DESC",
            countQuery = "SELECT COUNT(*) FROM purchases p WHERE p.shop_id = :shopId" + SEARCH,
            nativeQuery = true)
    Page<Purchase> search(@Param("shopId") Long shopId, @Param("supplierId") Long supplierId, @Param("status") String status,
                          @Param("productId") Long productId, @Param("pattern") String pattern, Pageable pageable);

    /** [bought in [from, to), still owed] over the shop's purchases that aren't cancelled. */
    @Query(value = """
            SELECT COALESCE(SUM(total_amount) FILTER (WHERE purchased_at >= :from AND purchased_at < :to), 0),
                   COALESCE(SUM(due_amount), 0)
            FROM purchases WHERE shop_id = :shopId AND status <> 'CANCELLED'""", nativeQuery = true)
    List<Object[]> summary(@Param("shopId") Long shopId, @Param("from") Instant from, @Param("to") Instant to);

    List<Purchase> findBySupplierId(Long supplierId);
    Optional<Purchase> findByIdAndShopId(Long id, Long shopId);
    Optional<Purchase> findByShopIdAndClientRequestId(Long shopId, String clientRequestId);

    /** Row lock for cancelling, so two cancels at once can't both reverse the purchase. */
    @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT p FROM Purchase p WHERE p.id = :id AND p.shop.id = :shopId")
    Optional<Purchase> findByIdAndShopIdForUpdate(@Param("id") Long id, @Param("shopId") Long shopId);

    /** The purchase's supplier id, read without loading the purchase: callers lock that supplier before the purchase. */
    @Query("SELECT p.supplier.id FROM Purchase p WHERE p.id = :id AND p.shop.id = :shopId")
    Optional<Long> findSupplierIdByIdAndShopId(@Param("id") Long id, @Param("shopId") Long shopId);

    /** A supplier's purchases that still have something due, oldest first, locked for applying a payment. */
    @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT p FROM Purchase p WHERE p.supplier.id = :supplierId AND p.status <> com.server.model.Purchase.Status.CANCELLED AND p.dueAmount > 0 ORDER BY p.purchasedAt ASC, p.id ASC")
    java.util.List<Purchase> findOpenBySupplierForUpdate(@org.springframework.data.repository.query.Param("supplierId") Long supplierId);

    @Query("SELECT COALESCE(SUM(p.totalAmount), 0) FROM Purchase p WHERE p.shop.id = :shopId AND p.purchasedAt >= :from AND p.purchasedAt < :to")
    BigDecimal sumTotalAmountBetween(@Param("shopId") Long shopId, @Param("from") Instant from, @Param("to") Instant to);
}
