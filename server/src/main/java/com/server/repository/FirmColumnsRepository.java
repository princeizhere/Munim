package com.server.repository;

import com.server.model.FirmColumns;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
public interface FirmColumnsRepository extends JpaRepository<FirmColumns, Long> {

    List<FirmColumns> findByShopId(Long shopId);

    Optional<FirmColumns> findByShopIdAndPage(Long shopId, String page);
}
