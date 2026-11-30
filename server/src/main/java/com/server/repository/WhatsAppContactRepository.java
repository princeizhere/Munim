package com.server.repository;

import com.server.model.WhatsAppContact;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface WhatsAppContactRepository extends JpaRepository<WhatsAppContact, Long> {

    Optional<WhatsAppContact> findByPhoneNumberIdAndContactKey(String phoneNumberId, String contactKey);

    Optional<WhatsAppContact> findFirstByPhoneNumberIdAndUserId(String phoneNumberId, String userId);
}
