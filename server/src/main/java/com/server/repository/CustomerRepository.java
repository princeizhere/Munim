package com.server.repository;

import com.server.model.Customer;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import java.util.List;
import java.util.Optional;

@Repository
public interface CustomerRepository extends JpaRepository<Customer, Long> {
    List<Customer> findByShopId(Long shopId);
    Optional<Customer> findByIdAndShopId(Long id, Long shopId);

    /**
     * One of the shop's customers, row-locked. Anything that changes what a customer owes
     * locks the customer before its bills and before products (account payments, bill saves,
     * edits, payments, returns, cancels), so they take turns in one order.
     */
    @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT c FROM Customer c WHERE c.id = :id AND c.shop.id = :shopId")
    Optional<Customer> findByIdAndShopIdForUpdate(@Param("id") Long id, @Param("shopId") Long shopId);

    /** These of the shop's customers, row-locked in id order by one statement (Postgres sorts, then locks). */
    @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT c FROM Customer c WHERE c.id IN :ids AND c.shop.id = :shopId ORDER BY c.id")
    List<Customer> lockAllByIdsAndShopId(@Param("ids") java.util.Collection<Long> ids, @Param("shopId") Long shopId);
    long countByShopId(Long shopId);

    /**
     * The firm's customers whose phone is one of these 10-digit mobiles, compared as CustomerService
     * does (digits only, a 91 or 0 in front dropped). The expression is the one uk_customers_shop_phone
     * (data.sql) is built on, so this is an index lookup, never a read of every customer.
     */
    @Query(value = """
            SELECT * FROM customers
            WHERE shop_id = :shopId AND regexp_replace(phone, '[^0-9]', '', 'g') <> ''
              AND (CASE WHEN regexp_replace(phone, '[^0-9]', '', 'g') ~ '^91[0-9]{10}$'
                        THEN substr(regexp_replace(phone, '[^0-9]', '', 'g'), 3)
                        WHEN regexp_replace(phone, '[^0-9]', '', 'g') ~ '^0[0-9]{10}$'
                        THEN substr(regexp_replace(phone, '[^0-9]', '', 'g'), 2)
                        ELSE regexp_replace(phone, '[^0-9]', '', 'g') END) IN (:mobiles)
            """, nativeQuery = true)
    List<Customer> findByShopIdAndMobileIn(@Param("shopId") Long shopId, @Param("mobiles") java.util.Collection<String> mobiles);

    /**
     * The firm's customers a new or edited customer could clash with: the same 10-digit mobile
     * (compared as {@link #findByShopIdAndMobileIn} does), or the same name ignoring case and extra
     * spaces. CustomerService makes the exact check (the city too) on these few rows, instead of
     * reading every customer of the firm.
     */
    @Query(value = """
            SELECT * FROM customers
            WHERE shop_id = :shopId
              AND (lower(btrim(regexp_replace(name, '\\s+', ' ', 'g'))) = lower(:name)
                   OR (CASE WHEN regexp_replace(phone, '[^0-9]', '', 'g') ~ '^91[0-9]{10}$'
                            THEN substr(regexp_replace(phone, '[^0-9]', '', 'g'), 3)
                            WHEN regexp_replace(phone, '[^0-9]', '', 'g') ~ '^0[0-9]{10}$'
                            THEN substr(regexp_replace(phone, '[^0-9]', '', 'g'), 2)
                            ELSE regexp_replace(phone, '[^0-9]', '', 'g') END) = :mobile)
            """, nativeQuery = true)
    List<Customer> findClashCandidates(@Param("shopId") Long shopId, @Param("name") String name, @Param("mobile") String mobile);
}
