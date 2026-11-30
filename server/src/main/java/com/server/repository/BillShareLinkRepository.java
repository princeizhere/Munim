package com.server.repository;

import com.server.model.BillShareLink;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Optional;

public interface BillShareLinkRepository extends JpaRepository<BillShareLink, Long> {
    Optional<BillShareLink> findByTokenHash(String tokenHash);

    /** Every link to the bill stops working (its customer was changed). */
    @Modifying
    @Query("DELETE FROM BillShareLink l WHERE l.billId = :billId")
    int deleteByBillId(@Param("billId") Long billId);
}
