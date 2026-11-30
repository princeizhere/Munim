package com.server.repository;

import com.server.model.SupplierPayment;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;
import java.util.List;
import java.util.Optional;

@Repository
public interface SupplierPaymentRepository extends JpaRepository<SupplierPayment, Long> {
    List<SupplierPayment> findBySupplierIdOrderByPaidAtDesc(Long supplierId);
    Optional<SupplierPayment> findFirstBySupplierIdOrderByPaidAtDesc(Long supplierId);

    /** Whether a request with this client id already recorded a payment to this supplier of the shop (a retried save). */
    boolean existsBySupplierIdAndSupplierShopIdAndClientRequestId(Long supplierId, Long shopId, String clientRequestId);
}
