package com.server.repository;

import com.server.model.WhatsAppEvent;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface WhatsAppEventRepository extends JpaRepository<WhatsAppEvent, Long> {

    /** 1 = first time (handle it), 0 = already handled. In the caller's transaction, so a failure frees the key. */
    @Modifying
    @Query(value = "INSERT INTO whatsapp_events (event_key, received_at) VALUES (:key, now()) ON CONFLICT (event_key) DO NOTHING",
            nativeQuery = true)
    int claim(@Param("key") String key);

    /** Forgets handled updates older than a time, a batch at a time (Meta sends one again for up to 7 days). */
    @Modifying
    @Query(value = "DELETE FROM whatsapp_events WHERE id IN (SELECT id FROM whatsapp_events WHERE received_at < :before LIMIT 5000)",
            nativeQuery = true)
    int purge(@Param("before") java.time.Instant before);
}
