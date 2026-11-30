package com.server.repository;

import com.server.model.SaleReturn;
import org.springframework.data.jpa.repository.JpaRepository;

public interface SaleReturnRepository extends JpaRepository<SaleReturn, Long> {
    long countByBillId(Long billId);

    boolean existsByBillIdAndShopIdAndClientRequestId(Long billId, Long shopId, String clientRequestId);
}
