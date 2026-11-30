package com.server.repository;

import com.server.model.EmailBounce;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface EmailBounceRepository extends JpaRepository<EmailBounce, Long> {

    Optional<EmailBounce> findByEmail(String email);

    @Query("select b from EmailBounce b where b.email in :emails")
    List<EmailBounce> findByEmails(@Param("emails") Collection<String> emails);
}
