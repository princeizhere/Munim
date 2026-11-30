package com.server.repository;

import com.server.model.TwoStepLogin;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Optional;

public interface TwoStepLoginRepository extends JpaRepository<TwoStepLogin, Long> {

    /** Row lock: two sign-ins sent together with one code can't both take it. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select t from TwoStepLogin t where t.userId = :userId")
    Optional<TwoStepLogin> findByIdForUpdate(@Param("userId") Long userId);
}
