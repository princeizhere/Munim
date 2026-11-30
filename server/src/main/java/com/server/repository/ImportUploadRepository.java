package com.server.repository;

import com.server.model.ImportUpload;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;
import java.util.UUID;

public interface ImportUploadRepository extends JpaRepository<ImportUpload, UUID> {

    /** An upload of this firm only: another firm's id reads as not found. */
    Optional<ImportUpload> findByIdAndShopId(UUID id, Long shopId);
}
