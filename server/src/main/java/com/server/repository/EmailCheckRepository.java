package com.server.repository;

import com.server.model.EmailCheck;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

public interface EmailCheckRepository extends JpaRepository<EmailCheck, Long> {

    /** The address's codes, newest first, locked: only the first one counts. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select c from EmailCheck c where c.email = :email order by c.createdAt desc, c.id desc")
    List<EmailCheck> findNewestForUpdate(@Param("email") String email, org.springframework.data.domain.Pageable page);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select c from EmailCheck c where c.tokenHash = :hash")
    Optional<EmailCheck> findByTokenHashForUpdate(@Param("hash") String hash);

    /** Codes older than a day are of no use to anyone. */
    @Modifying
    @Query("delete from EmailCheck c where c.createdAt < :before")
    int deleteOlderThan(@Param("before") Instant before);
}
