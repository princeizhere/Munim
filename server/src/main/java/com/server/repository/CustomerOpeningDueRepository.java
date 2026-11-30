package com.server.repository;

import com.server.model.CustomerOpeningDue;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import jakarta.persistence.LockModeType;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

@Repository
public interface CustomerOpeningDueRepository extends JpaRepository<CustomerOpeningDue, Long> {

    /** A customer's opening dues, oldest first (no date first), cleared ones included. */
    @Query("SELECT d FROM CustomerOpeningDue d WHERE d.customer.id = :customerId"
            + " ORDER BY d.billDate ASC NULLS FIRST, d.id ASC")
    List<CustomerOpeningDue> findByCustomerOldestFirst(@Param("customerId") Long customerId);

    /** What the customer still owes on their opening dues, all together (0 for none). */
    @Query("SELECT COALESCE(SUM(d.dueAmount), 0) FROM CustomerOpeningDue d WHERE d.customer.id = :customerId")
    java.math.BigDecimal sumDueByCustomer(@Param("customerId") Long customerId);

    /** The opening dues still owed on, oldest first, locked for applying a payment (after the customer). */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT d FROM CustomerOpeningDue d WHERE d.customer.id = :customerId AND d.dueAmount > 0"
            + " ORDER BY d.billDate ASC NULLS FIRST, d.id ASC")
    List<CustomerOpeningDue> findOpenByCustomerForUpdate(@Param("customerId") Long customerId);

    /** Every opening due of these customers, paid or not: what an import compares its lines with (customer loaded too). */
    @Query("SELECT d FROM CustomerOpeningDue d JOIN FETCH d.customer WHERE d.customer.id IN :customerIds")
    List<CustomerOpeningDue> findByCustomerIdIn(@Param("customerIds") Collection<Long> customerIds);

    /** One opening due of the customer in the firm, locked for editing or deleting it (after the customer). */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT d FROM CustomerOpeningDue d WHERE d.id = :id AND d.customer.id = :customerId AND d.shop.id = :shopId")
    Optional<CustomerOpeningDue> findForUpdate(@Param("id") Long id, @Param("customerId") Long customerId,
                                               @Param("shopId") Long shopId);
}
