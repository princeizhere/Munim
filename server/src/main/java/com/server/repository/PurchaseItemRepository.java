package com.server.repository;

import com.server.model.PurchaseItem;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.Collection;
import java.util.List;

@Repository
public interface PurchaseItemRepository extends JpaRepository<PurchaseItem, Long> {
    List<PurchaseItem> findByPurchaseId(Long purchaseId);

    /** A purchase's lines in the order they were saved. */
    List<PurchaseItem> findByPurchaseIdOrderByIdAsc(Long purchaseId);

    /**
     * [productId, unit cost] of each of these products' latest purchase (a line bought by the box: a
     * piece's, the box's ÷ its pieces; cancelled purchases left
     * out; the newest by purchase date, then the latest line), in one query.
     */
    @Query(value = """
            SELECT DISTINCT ON (pi.product_id) pi.product_id, ROUND(pi.cost_price / COALESCE(pi.pack_size, 1), 2) FROM purchase_items pi
              JOIN purchases p ON p.id = pi.purchase_id
             WHERE pi.product_id IN (:productIds) AND p.status <> 'CANCELLED'
               AND pi.cost_price IS NOT NULL AND pi.cost_price > 0
             ORDER BY pi.product_id, p.purchased_at DESC, pi.id DESC
            """, nativeQuery = true)
    List<Object[]> findLatestCosts(@Param("productIds") Collection<Long> productIds);
}
