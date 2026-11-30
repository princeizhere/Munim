package com.server.repository;

import com.server.model.CustomerPayment;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import java.util.List;

@Repository
public interface CustomerPaymentRepository extends JpaRepository<CustomerPayment, Long> {
    List<CustomerPayment> findByCustomerIdOrderByPaidAtDesc(Long customerId);

    /** Each of these customers' latest payment, one row per customer, picked in SQL (not every payment read). */
    @Query(value = "SELECT DISTINCT ON (customer_id) * FROM customer_payments WHERE customer_id IN (:customerIds)"
            + " ORDER BY customer_id, paid_at DESC, id DESC", nativeQuery = true)
    List<CustomerPayment> findLatestByCustomerIdIn(@Param("customerIds") List<Long> customerIds);

    /** Whether a request with this client id already recorded a payment for this customer of the shop (a retried save). */
    boolean existsByCustomerIdAndCustomerShopIdAndClientRequestId(Long customerId, Long shopId, String clientRequestId);

    /**
     * Whether a request with this client id already recorded money for any customer of the shop: a bill
     * payment moved off its bill to the customer's lump sum keeps its id (CustomerPaymentShares).
     */
    boolean existsByCustomerShopIdAndClientRequestId(Long shopId, String clientRequestId);

    /** Which of these client ids this customer of the shop already has a payment under, in one query. */
    @Query("SELECT p.clientRequestId FROM CustomerPayment p WHERE p.customer.id = :customerId"
            + " AND p.customer.shop.id = :shopId AND p.clientRequestId IN :ids")
    List<String> findClientRequestIds(@Param("customerId") Long customerId, @Param("shopId") Long shopId,
                                      @Param("ids") java.util.Collection<String> ids);

    /** The payment a request with this client id already recorded for this customer of the shop (a retried save). */
    java.util.Optional<CustomerPayment> findFirstByCustomerIdAndCustomerShopIdAndClientRequestId(Long customerId, Long shopId, String clientRequestId);

    /** The customer's payments with advance left in them, oldest first (through ix_customer_payments_customer). */
    @Query("SELECT p FROM CustomerPayment p WHERE p.customer.id = :customerId AND p.unapplied > 0 ORDER BY p.paidAt, p.id")
    List<CustomerPayment> findAdvances(@Param("customerId") Long customerId);
}
