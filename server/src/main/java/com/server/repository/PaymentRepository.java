package com.server.repository;

import com.server.model.Payment;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;
import java.util.List;
import java.util.Optional;

@Repository
public interface PaymentRepository extends JpaRepository<Payment, Long> {
    List<Payment> findByBillId(Long billId);

    /** The bill shares of these Customers-page payments (which bills each one paid). */
    List<Payment> findByCustomerPaymentIdIn(java.util.Collection<Long> customerPaymentIds);

    /** The payment a request with this client id already took on this bill of the shop (a retried save). */
    Optional<Payment> findByBillIdAndBillShopIdAndClientRequestId(Long billId, Long shopId, String clientRequestId);
}
