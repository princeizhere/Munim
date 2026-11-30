package com.server.repository;

import com.server.model.OpeningDuePayment;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.Collection;
import java.util.List;

@Repository
public interface OpeningDuePaymentRepository extends JpaRepository<OpeningDuePayment, Long> {
    List<OpeningDuePayment> findByCustomerPaymentIdIn(Collection<Long> customerPaymentIds);

    List<OpeningDuePayment> findByOpeningDueIdInOrderByPaidAtAsc(Collection<Long> openingDueIds);

    boolean existsByOpeningDueId(Long openingDueId);
}
