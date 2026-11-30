package com.server.repository;

import com.server.model.WarehouseStock;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.math.BigDecimal;
import java.util.Collection;
import java.util.List;

public interface WarehouseStockRepository extends JpaRepository<WarehouseStock, Long> {

    /**
     * Every godown's row of these products, locked in product then godown order by one statement
     * (callers hold the products' locks already).
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT ws FROM WarehouseStock ws WHERE ws.product.id IN :productIds ORDER BY ws.product.id, ws.warehouse.id")
    List<WarehouseStock> lockByProductIds(@Param("productIds") Collection<Long> productIds);

    /** [warehouseId, quantity] of every row of one product, read without a lock (for showing). */
    @Query("SELECT ws.warehouse.id, ws.quantity FROM WarehouseStock ws WHERE ws.product.id = :productId")
    List<Object[]> quantitiesOfProduct(@Param("productId") Long productId);

    /**
     * [warehouseId, productId, quantity] of these products in every warehouse of the shop (a page of
     * the stock list), deleted products left out: their units are no longer stock anyone can sell or
     * move. A product with no row anywhere (it hasn't moved since warehouses came in) is listed with
     * its whole stock in {@code defaultId}, the default.
     */
    @Query(value = """
            SELECT ws.warehouse_id, ws.product_id, ws.quantity FROM warehouse_stock ws
              JOIN warehouses w ON w.id = ws.warehouse_id JOIN products p ON p.id = ws.product_id
             WHERE w.shop_id = :shopId AND p.is_active = true AND ws.product_id IN (:productIds)
            UNION ALL
            SELECT CAST(:defaultId AS bigint), p.id, COALESCE(p.stock_quantity, 0) FROM products p
             WHERE p.shop_id = :shopId AND p.is_active = true AND p.id IN (:productIds)
               AND NOT EXISTS (SELECT 1 FROM warehouse_stock ws JOIN warehouses w ON w.id = ws.warehouse_id
                                WHERE ws.product_id = p.id AND w.shop_id = :shopId)""", nativeQuery = true)
    List<Object[]> findRowsOfProducts(@Param("shopId") Long shopId, @Param("defaultId") Long defaultId,
                                      @Param("productIds") Collection<Long> productIds);

    /**
     * One warehouse's stock list, a page at a time by product name: [productId, name, unit, quantity]
     * of the products not deleted that it holds (or is short of; only those it holds with
     * {@code inStock}), found by name or barcode ({@code like}: a lower-case LIKE pattern, "%" for
     * all). The default ({@code isDefault}) also holds the products with no row yet.
     */
    @Query(value = """
            SELECT p.id, p.name, p.unit, x.quantity
              FROM (SELECT ws.product_id, ws.quantity FROM warehouse_stock ws WHERE ws.warehouse_id = :warehouseId
                    UNION ALL
                    SELECT p0.id, COALESCE(p0.stock_quantity, 0) FROM products p0
                     WHERE :isDefault AND p0.shop_id = :shopId
                       AND NOT EXISTS (SELECT 1 FROM warehouse_stock ws JOIN warehouses w ON w.id = ws.warehouse_id
                                        WHERE ws.product_id = p0.id AND w.shop_id = :shopId)) x
              JOIN products p ON p.id = x.product_id
             WHERE p.shop_id = :shopId AND p.is_active = true AND x.quantity <> 0 AND (x.quantity > 0 OR NOT :inStock)
               AND (lower(p.name) LIKE :like OR lower(COALESCE(p.barcode, '')) LIKE :like)
             ORDER BY p.name, p.id""",
            countQuery = """
            SELECT COUNT(*)
              FROM (SELECT ws.product_id, ws.quantity FROM warehouse_stock ws WHERE ws.warehouse_id = :warehouseId
                    UNION ALL
                    SELECT p0.id, COALESCE(p0.stock_quantity, 0) FROM products p0
                     WHERE :isDefault AND p0.shop_id = :shopId
                       AND NOT EXISTS (SELECT 1 FROM warehouse_stock ws JOIN warehouses w ON w.id = ws.warehouse_id
                                        WHERE ws.product_id = p0.id AND w.shop_id = :shopId)) x
              JOIN products p ON p.id = x.product_id
             WHERE p.shop_id = :shopId AND p.is_active = true AND x.quantity <> 0 AND (x.quantity > 0 OR NOT :inStock)
               AND (lower(p.name) LIKE :like OR lower(COALESCE(p.barcode, '')) LIKE :like)""", nativeQuery = true)
    Page<Object[]> findStockIn(@Param("shopId") Long shopId, @Param("warehouseId") Long warehouseId,
                               @Param("isDefault") boolean isDefault, @Param("inStock") boolean inStock,
                               @Param("like") String like, Pageable pageable);

    /**
     * [products at or under their low-stock level, value at cost] in one warehouse, over every product
     * not deleted (one it doesn't hold counts as 0 there), as the stock page's cards show for it.
     */
    @Query(value = """
            SELECT COUNT(*) FILTER (WHERE q.qty <= COALESCE(q.threshold, 0)), COALESCE(SUM(q.qty * COALESCE(q.cost, 0)), 0)
              FROM (SELECT p.low_stock_threshold AS threshold, p.cost_price AS cost,
                           COALESCE(ws.quantity, CASE WHEN :isDefault AND NOT EXISTS (
                                   SELECT 1 FROM warehouse_stock x JOIN warehouses w ON w.id = x.warehouse_id
                                    WHERE x.product_id = p.id AND w.shop_id = :shopId)
                                THEN COALESCE(p.stock_quantity, 0) ELSE 0 END) AS qty
                      FROM products p LEFT JOIN warehouse_stock ws ON ws.product_id = p.id AND ws.warehouse_id = :warehouseId
                     WHERE p.shop_id = :shopId AND p.is_active = true) q""", nativeQuery = true)
    List<Object[]> summaryOf(@Param("shopId") Long shopId, @Param("warehouseId") Long warehouseId,
                             @Param("isDefault") boolean isDefault);

    /**
     * {@link #summaryOf} over several warehouses together (the stock page's godown filter with more than
     * one ticked): each product's stock is what those warehouses hold between them.
     */
    @Query(value = """
            SELECT COUNT(*) FILTER (WHERE q.qty <= COALESCE(q.threshold, 0)), COALESCE(SUM(q.qty * COALESCE(q.cost, 0)), 0)
              FROM (SELECT p.low_stock_threshold AS threshold, p.cost_price AS cost,
                           COALESCE((SELECT SUM(ws.quantity) FROM warehouse_stock ws
                                      WHERE ws.product_id = p.id AND ws.warehouse_id IN (:warehouseIds)), 0)
                           + CASE WHEN :withDefault AND NOT EXISTS (
                                   SELECT 1 FROM warehouse_stock x JOIN warehouses w ON w.id = x.warehouse_id
                                    WHERE x.product_id = p.id AND w.shop_id = :shopId)
                                THEN COALESCE(p.stock_quantity, 0) ELSE 0 END AS qty
                      FROM products p
                     WHERE p.shop_id = :shopId AND p.is_active = true) q""", nativeQuery = true)
    List<Object[]> summaryOfMany(@Param("shopId") Long shopId, @Param("warehouseIds") Collection<Long> warehouseIds,
                                 @Param("withDefault") boolean withDefault);

    /**
     * [warehouseId, products] for each of the shop's warehouses: how many products not deleted it
     * holds stock of (or is short of), the default ({@code defaultId}) with the products that have
     * no row yet. Grouped counts, not every row of the shop.
     */
    @Query(value = """
            SELECT ws.warehouse_id, COUNT(*) FROM warehouse_stock ws
              JOIN warehouses w ON w.id = ws.warehouse_id JOIN products p ON p.id = ws.product_id
             WHERE w.shop_id = :shopId AND p.is_active = true AND ws.quantity <> 0
             GROUP BY ws.warehouse_id
            UNION ALL
            SELECT CAST(:defaultId AS bigint), COUNT(*) FROM products p
             WHERE p.shop_id = :shopId AND p.is_active = true AND COALESCE(p.stock_quantity, 0) <> 0
               AND NOT EXISTS (SELECT 1 FROM warehouse_stock ws JOIN warehouses w ON w.id = ws.warehouse_id
                                WHERE ws.product_id = p.id AND w.shop_id = :shopId)""", nativeQuery = true)
    List<Object[]> countProductsPerWarehouse(@Param("shopId") Long shopId, @Param("defaultId") Long defaultId);

    @Query("SELECT COALESCE(SUM(ws.quantity), 0) FROM WarehouseStock ws WHERE ws.warehouse.id = :warehouseId")
    BigDecimal sumQuantityByWarehouseId(@Param("warehouseId") Long warehouseId);

    /**
     * How many products one of the shop's warehouses holds stock of (or is short of), counted from
     * the rows {@link #findRowsOfProducts} lists: its rows of products not deleted with a quantity
     * other than 0, and, when it's the default ({@code isDefault}), the products with no row yet
     * and a stock other than 0. One count, not every row of the shop.
     */
    @Query(value = """
            SELECT (SELECT COUNT(*) FROM warehouse_stock ws JOIN products p ON p.id = ws.product_id
                     WHERE ws.warehouse_id = :warehouseId AND p.is_active = true AND ws.quantity <> 0)
                 + (SELECT COUNT(*) FROM products p
                     WHERE :isDefault AND p.shop_id = :shopId AND p.is_active = true AND COALESCE(p.stock_quantity, 0) <> 0
                       AND NOT EXISTS (SELECT 1 FROM warehouse_stock ws JOIN warehouses w ON w.id = ws.warehouse_id
                                        WHERE ws.product_id = p.id AND w.shop_id = :shopId))""", nativeQuery = true)
    long countProductsIn(@Param("shopId") Long shopId, @Param("warehouseId") Long warehouseId, @Param("isDefault") boolean isDefault);

    /**
     * Places the stock of every product of the shop that has no warehouse row yet (it counts
     * towards the default) in this warehouse: done to the old default just before another
     * warehouse becomes the default, so that stock stays where it was. Those products are
     * locked first, in id order, as for any stock move, so a sale of one waits rather than
     * placing it twice.
     */
    @Modifying
    @Query(value = """
            INSERT INTO warehouse_stock (warehouse_id, product_id, quantity)
            SELECT :warehouseId, p.id, COALESCE(p.stock_quantity, 0) FROM products p
             WHERE p.shop_id = :shopId
               AND NOT EXISTS (SELECT 1 FROM warehouse_stock ws WHERE ws.product_id = p.id)
             ORDER BY p.id FOR UPDATE OF p
            ON CONFLICT DO NOTHING""", nativeQuery = true)
    int placeUnplacedStock(@Param("shopId") Long shopId, @Param("warehouseId") Long warehouseId);
}
