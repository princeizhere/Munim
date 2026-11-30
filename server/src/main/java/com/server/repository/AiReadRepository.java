package com.server.repository;

import com.server.importing.ImportTarget;
import com.server.model.AiRead;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface AiReadRepository extends JpaRepository<AiRead, Long> {

    /** A firm's cached read (vision). */
    Optional<AiRead> findFirstByShopIdAndSha256AndTargetAndPromptVersion(Long shopId, String sha256, ImportTarget target,
                                                                         String promptVersion);

    /**
     * A firm's newest kept read of a file for a target, under any version of one prompt (the
     * version's start, "bill-image@" or "t:bill-image@"): a file is read once and that reading is
     * shown on Products and Update Inventory alike, even after the prompt changed (owner, 15 Nov 2026).
     */
    Optional<AiRead> findFirstByShopIdAndSha256AndTargetAndPromptVersionStartingWithOrderByCreatedAtDesc(
            Long shopId, String sha256, ImportTarget target, String promptStart);

    /** A global cached answer (mapping, no firm). */
    Optional<AiRead> findFirstByShopIdIsNullAndSha256AndTargetAndPromptVersion(String sha256, ImportTarget target,
                                                                              String promptVersion);
}
