package com.server.repository;

import com.server.model.SignInHandoff;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.Optional;

public interface SignInHandoffRepository extends JpaRepository<SignInHandoff, Long> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select h from SignInHandoff h where h.codeHash = :hash")
    Optional<SignInHandoff> findByHashForUpdate(@Param("hash") String hash);

    @Modifying
    @Query("delete from SignInHandoff h where h.expiresAt < :now")
    int deleteExpired(@Param("now") Instant now);
}
