package com.server.repository;

import com.server.model.WhatsAppConnection;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

public interface WhatsAppConnectionRepository extends JpaRepository<WhatsAppConnection, Long> {

    Optional<WhatsAppConnection> findByShopId(Long shopId);

    /** The firm (if any) a number is connected to now (connected or waiting to be reconnected). */
    @Query("SELECT c FROM WhatsAppConnection c WHERE c.phoneNumberId = :phoneNumberId AND c.status <> com.server.model.WhatsAppConnection.Status.DISCONNECTED")
    Optional<WhatsAppConnection> findActiveByPhoneNumberId(@Param("phoneNumberId") String phoneNumberId);

    /** Every firm on a WhatsApp account (template and account webhooks name the account, not the number). */
    @Query("SELECT c FROM WhatsAppConnection c WHERE c.wabaId = :wabaId AND c.status <> com.server.model.WhatsAppConnection.Status.DISCONNECTED")
    List<WhatsAppConnection> findActiveByWabaId(@Param("wabaId") String wabaId);

    /** The firm on Meta's test number, if any. */
    @Query("SELECT c FROM WhatsAppConnection c WHERE c.mode = com.server.model.WhatsAppConnection.Mode.TEST AND c.status <> com.server.model.WhatsAppConnection.Status.DISCONNECTED")
    List<WhatsAppConnection> findActiveTest();
}
