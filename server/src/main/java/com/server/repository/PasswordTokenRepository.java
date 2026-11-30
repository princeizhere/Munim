package com.server.repository;

import com.server.model.PasswordToken;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.Optional;

public interface PasswordTokenRepository extends JpaRepository<PasswordToken, Long> {

    @Query("select t from PasswordToken t join fetch t.user where t.tokenHash = :hash")
    Optional<PasswordToken> findByHash(@Param("hash") String hash);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select t from PasswordToken t join fetch t.user where t.tokenHash = :hash")
    Optional<PasswordToken> findByHashForUpdate(@Param("hash") String hash);

    /** A new link replaces any earlier unused one for the same person. */
    @Modifying
    @Query("update PasswordToken t set t.usedAt = :now where t.user.id = :userId and t.usedAt is null")
    int retireUnused(@Param("userId") Long userId, @Param("now") Instant now);
}
