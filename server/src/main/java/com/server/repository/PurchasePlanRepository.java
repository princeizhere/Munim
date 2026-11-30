package com.server.repository;

import com.server.model.PurchasePlan;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface PurchasePlanRepository extends JpaRepository<PurchasePlan, Long> {
    List<PurchasePlan> findByShopIdOrderByCreatedAtDesc(Long shopId);
    List<PurchasePlan> findByShopIdAndStatusOrderByCreatedAtDesc(Long shopId, PurchasePlan.Status status);

    /**
     * A page of the firm's plans, any status, newest first (ix_purchase_plans_shop_created): with a
     * {@code pattern} (lower case, LIKE with \ as escape), only those whose product (deleted ones too),
     * supplier or note has it; {@code ''} for every plan.
     */
    @Query(value = "SELECT p.* FROM purchase_plans p LEFT JOIN products pr ON pr.id = p.product_id"
            + " LEFT JOIN suppliers s ON s.id = p.supplier_id WHERE p.shop_id = :shopId" + PLAN_SEARCH
            + " ORDER BY p.created_at DESC, p.id DESC",
            countQuery = "SELECT COUNT(*) FROM purchase_plans p LEFT JOIN products pr ON pr.id = p.product_id"
            + " LEFT JOIN suppliers s ON s.id = p.supplier_id WHERE p.shop_id = :shopId" + PLAN_SEARCH,
            nativeQuery = true)
    Page<PurchasePlan> findPage(@Param("shopId") Long shopId, @Param("pattern") String pattern, Pageable pageable);

    String PLAN_SEARCH = " AND (:pattern = '' OR lower(pr.name) LIKE :pattern ESCAPE '\\'"
            + " OR lower(s.name) LIKE :pattern ESCAPE '\\' OR lower(p.notes) LIKE :pattern ESCAPE '\\')";
    Optional<PurchasePlan> findByIdAndShopId(Long id, Long shopId);

    /** Row lock on one plan, so an edit or dismiss and a purchase fulfilling it take turns. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT p FROM PurchasePlan p WHERE p.id = :id AND p.shop.id = :shopId")
    Optional<PurchasePlan> findByIdAndShopIdForUpdate(@Param("id") Long id, @Param("shopId") Long shopId);

    /**
     * Row locks on these plans of the firm, taken in id order so two purchases naming the same
     * plans can't deadlock. Another firm's plan is never locked (it just isn't returned).
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT p FROM PurchasePlan p WHERE p.id IN :ids AND p.shop.id = :shopId ORDER BY p.id")
    List<PurchasePlan> findAllByIdAndShopIdForUpdate(@Param("ids") Collection<Long> ids, @Param("shopId") Long shopId);
}
