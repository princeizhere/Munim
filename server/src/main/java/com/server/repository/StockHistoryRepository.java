package com.server.repository;

import com.server.model.StockHistory;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;
import java.util.List;

@Repository
public interface StockHistoryRepository extends JpaRepository<StockHistory, Long> {
    /** A page of one product's stock moves, newest first (a busy product has one per sale). */
    List<StockHistory> findByProductIdOrderByChangedAtDescIdDesc(Long productId, Pageable pageable);
}
