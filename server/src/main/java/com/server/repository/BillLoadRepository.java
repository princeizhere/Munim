package com.server.repository;

import com.server.model.BillLoad;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.Collection;
import java.util.List;

@Repository
public interface BillLoadRepository extends JpaRepository<BillLoad, Long> {

    /** A bill's loads, in the order they were loaded. */
    List<BillLoad> findByBillIdOrderByLoadedAtAscIdAsc(Long billId);

    /** The loads of a page of bills, in the order they were loaded. */
    List<BillLoad> findByBillIdInOrderByLoadedAtAscIdAsc(Collection<Long> billIds);

    /** Whether a load request with this id was already saved in the firm (a retry). */
    boolean existsByShopIdAndClientRequestId(Long shopId, String clientRequestId);
}
