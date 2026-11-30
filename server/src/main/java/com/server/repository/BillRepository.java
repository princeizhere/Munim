package com.server.repository;

import com.server.dto.bill.BillRow;
import com.server.model.Bill;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

@Repository
public interface BillRepository extends JpaRepository<Bill, Long> {

    /** Newest first; bills saved in the same instant by id, so paging never skips or repeats one. */
    Page<Bill> findByShopIdOrderByCreatedAtDescIdDesc(Long shopId, Pageable pageable);

    /**
     * The same order, only bills whose number or customer's name matches {@code pattern}
     * (lower case, LIKE with \ as escape) and, unless {@code anyCustomer}, of any of {@code customerIds}.
     */
    @Query(value = "SELECT b FROM Bill b LEFT JOIN b.customer c WHERE b.shop.id = :shopId"
            + " AND (:anyCustomer = true OR c.id IN :customerIds)"
            + " AND (LOWER(b.billNumber) LIKE :pattern ESCAPE '\\' OR LOWER(c.name) LIKE :pattern ESCAPE '\\')"
            + " ORDER BY b.createdAt DESC, b.id DESC",
            countQuery = "SELECT COUNT(b) FROM Bill b LEFT JOIN b.customer c WHERE b.shop.id = :shopId"
            + " AND (:anyCustomer = true OR c.id IN :customerIds)"
            + " AND (LOWER(b.billNumber) LIKE :pattern ESCAPE '\\' OR LOWER(c.name) LIKE :pattern ESCAPE '\\')")
    Page<Bill> search(@Param("shopId") Long shopId, @Param("anyCustomer") boolean anyCustomer,
                      @Param("customerIds") Collection<Long> customerIds,
                      @Param("pattern") String pattern, Pageable pageable);

    Optional<Bill> findByIdAndShopId(Long id, Long shopId);

    /**
     * One bill with its customer, firm, maker and godown, and its lines (oldest first) with their
     * godowns, in one read: what its panel shows, without a query for each.
     */
    @Query("SELECT b FROM Bill b JOIN FETCH b.shop LEFT JOIN FETCH b.customer LEFT JOIN FETCH b.createdBy"
            + " LEFT JOIN FETCH b.warehouse LEFT JOIN FETCH b.items i LEFT JOIN FETCH i.warehouse"
            + " WHERE b.id = :id AND b.shop.id = :shopId ORDER BY i.id")
    Optional<Bill> findWholeByIdAndShopId(@Param("id") Long id, @Param("shopId") Long shopId);

    /** The same bill's payments with who took each, in one read (into the bill already read). */
    @Query("SELECT b FROM Bill b LEFT JOIN FETCH b.payments p LEFT JOIN FETCH p.receivedBy WHERE b.id = :id")
    Optional<Bill> fetchPayments(@Param("id") Long id);

    /** The Bill Ledger's rows, newest first: one query, no lines, payments or returns ({@link BillRow}). */
    @Query(value = "SELECT new com.server.dto.bill.BillRow(b.id, b.billNumber, c.id, c.name, b.createdAt, u.name,"
            + " b.totalAmount, b.paidAmount, b.dueAmount, b.returnedAmount, b.status, b.extra)"
            + " FROM Bill b LEFT JOIN b.customer c LEFT JOIN b.createdBy u WHERE b.shop.id = :shopId"
            + " ORDER BY b.createdAt DESC, b.id DESC",
            countQuery = "SELECT COUNT(b) FROM Bill b WHERE b.shop.id = :shopId")
    Page<BillRow> findRows(@Param("shopId") Long shopId, Pageable pageable);

    /** {@link #findRows} with {@link #search}'s filter. */
    @Query(value = "SELECT new com.server.dto.bill.BillRow(b.id, b.billNumber, c.id, c.name, b.createdAt, u.name,"
            + " b.totalAmount, b.paidAmount, b.dueAmount, b.returnedAmount, b.status, b.extra)"
            + " FROM Bill b LEFT JOIN b.customer c LEFT JOIN b.createdBy u WHERE b.shop.id = :shopId"
            + " AND (:anyCustomer = true OR c.id IN :customerIds)"
            + " AND (LOWER(b.billNumber) LIKE :pattern ESCAPE '\\' OR LOWER(c.name) LIKE :pattern ESCAPE '\\')"
            + " ORDER BY b.createdAt DESC, b.id DESC",
            countQuery = "SELECT COUNT(b) FROM Bill b LEFT JOIN b.customer c WHERE b.shop.id = :shopId"
            + " AND (:anyCustomer = true OR c.id IN :customerIds)"
            + " AND (LOWER(b.billNumber) LIKE :pattern ESCAPE '\\' OR LOWER(c.name) LIKE :pattern ESCAPE '\\')")
    Page<BillRow> searchRows(@Param("shopId") Long shopId, @Param("anyCustomer") boolean anyCustomer,
                             @Param("customerIds") Collection<Long> customerIds,
                             @Param("pattern") String pattern, Pageable pageable);

    Optional<Bill> findByShopIdAndClientRequestId(Long shopId, String clientRequestId);

    /** Row lock for editing, so two edits (or an edit and a payment) can't interleave. */
    @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT b FROM Bill b WHERE b.id = :id AND b.shop.id = :shopId")
    Optional<Bill> findByIdAndShopIdForUpdate(@Param("id") Long id, @Param("shopId") Long shopId);

    /** These of the shop's bills, row-locked in id order by one statement (Postgres sorts, then locks). */
    @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT b FROM Bill b WHERE b.id IN :ids AND b.shop.id = :shopId ORDER BY b.id")
    List<Bill> lockAllByIdsAndShopId(@Param("ids") java.util.Collection<Long> ids, @Param("shopId") Long shopId);

    /**
     * The bill's customer id (empty for a walk-in bill or no such bill), read without loading the
     * bill: callers lock that customer before the bill.
     */
    @Query("SELECT c.id FROM Bill b LEFT JOIN b.customer c WHERE b.id = :id AND b.shop.id = :shopId")
    Optional<Long> findCustomerIdByIdAndShopId(@Param("id") Long id, @Param("shopId") Long shopId);

    /** A customer's active bills that still have something due, oldest first, locked for applying a payment. */
    @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT b FROM Bill b WHERE b.customer.id = :customerId AND b.status = com.server.model.Bill.BillStatus.ACTIVE AND b.dueAmount > 0 ORDER BY b.createdAt ASC, b.id ASC")
    List<Bill> findOpenByCustomerForUpdate(@Param("customerId") Long customerId);

    long countByShopId(Long shopId);

    List<Bill> findByShopIdAndCreatedAtBetween(Long shopId, Instant from, Instant to);

    /** A customer's bills in the firm, only what Bill History adds up (no lines, no people), in any order. */
    @Query("SELECT b.createdAt AS createdAt, b.totalAmount AS totalAmount, b.status AS status FROM Bill b"
            + " WHERE b.customer.id = :customerId AND b.shop.id = :shopId")
    List<BillFigures> findFiguresByCustomer(@Param("customerId") Long customerId, @Param("shopId") Long shopId);

    /** A customer's bills in the firm made in [from, to), newest first, with who made each. */
    @Query("SELECT b FROM Bill b LEFT JOIN FETCH b.createdBy WHERE b.customer.id = :customerId AND b.shop.id = :shopId"
            + " AND b.createdAt >= :from AND b.createdAt < :to ORDER BY b.createdAt DESC, b.id DESC")
    List<Bill> findByCustomerBetween(@Param("customerId") Long customerId, @Param("shopId") Long shopId,
                                     @Param("from") Instant from, @Param("to") Instant to);

    /** These bills with their customer, maker and godown in the same read (one page of Loading &amp; Delivery). */
    @Query("SELECT b FROM Bill b LEFT JOIN FETCH b.customer LEFT JOIN FETCH b.createdBy LEFT JOIN FETCH b.warehouse"
            + " WHERE b.id IN :ids")
    List<Bill> findWithPartiesByIdIn(@Param("ids") java.util.Collection<Long> ids);

    /** Projection for {@link #findFiguresByCustomer}. */
    interface BillFigures {
        Instant getCreatedAt();
        java.math.BigDecimal getTotalAmount();
        Bill.BillStatus getStatus();
    }

    /**
     * Highest daily sequence used by this shop for bill numbers starting with {@code prefix} ("DD-MM-YY-").
     * Only plain "DD-MM-YY-NNNN" numbers count; others (e.g. a de-duplicated "…-0005-12") are skipped
     * so the cast can't fail.
     */
    @Query(value = "SELECT MAX(CAST(SUBSTRING(bill_number, LENGTH(:prefix) + 1) AS int)) FROM bills"
            + " WHERE shop_id = :shopId AND bill_number LIKE :prefix || '%'"
            + " AND SUBSTRING(bill_number, LENGTH(:prefix) + 1) ~ '^[0-9]{1,9}$'", nativeQuery = true)
    Integer findMaxBillSequence(@Param("shopId") Long shopId, @Param("prefix") String prefix);

    /**
     * Net sales (bill totals minus goods returned) and the number of active bills on each day in
     * [from, to) that has any, days in zone {@code tz}: rows of ISO date, sales, count. Summed in
     * SQL, so a year's chart never loads a year of bills.
     */
    @Query(value = "SELECT CAST(CAST((created_at AT TIME ZONE :tz) AS date) AS text),"
            + " COALESCE(SUM(total_amount - COALESCE(returned_amount, 0)), 0), COUNT(*)"
            + " FROM bills WHERE shop_id = :shopId AND status = 'ACTIVE' AND created_at >= :from AND created_at < :to"
            + " GROUP BY 1", nativeQuery = true)
    List<Object[]> sumSalesByDayBetween(@Param("shopId") Long shopId, @Param("tz") String tz,
                                        @Param("from") Instant from, @Param("to") Instant to);

    /**
     * Net sales (less returned units) per product category on active bills in a window.
     * Each bill's discount is shared across its lines in proportion to their value (a line
     * worth 40% of the subtotal carries 40% of the discount), as overall sales count the
     * discounted bill totals; returned units come off at the same discounted rate.
     * Native SQL with LEFT JOINs, so no line is ever lost: a custom line, a product with
     * no category and a deleted product (the is_active restriction, written out) all come
     * back with a null category name.
     */
    @Query(value = """
            SELECT c.name AS "categoryName",
                   ROUND(SUM((bi.total_price - ROUND(bi.unit_price * COALESCE(bi.returned_quantity, 0), 2))
                             * COALESCE((b.subtotal - COALESCE(b.discount_amount, 0)) / NULLIF(b.subtotal, 0), 1)), 2) AS "sales"
            FROM bills b
            JOIN bill_items bi ON bi.bill_id = b.id
            LEFT JOIN products p ON p.id = bi.product_id AND p.is_active = true
            LEFT JOIN categories c ON c.id = p.category_id
            WHERE b.shop_id = :shopId AND b.created_at >= :from AND b.created_at < :to AND b.status = 'ACTIVE'
            GROUP BY c.name
            """, nativeQuery = true)
    List<CategorySalesView> sumSalesByCategoryBetween(@Param("shopId") Long shopId, @Param("from") Instant from,
                                                      @Param("to") Instant to);

    /** Projection for {@link #sumSalesByCategoryBetween}. */
    interface CategorySalesView {
        String getCategoryName();
        java.math.BigDecimal getSales();
    }
}
