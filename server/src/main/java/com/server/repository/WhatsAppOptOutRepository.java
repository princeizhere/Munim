package com.server.repository;

import com.server.model.WhatsAppOptOut;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface WhatsAppOptOutRepository extends JpaRepository<WhatsAppOptOut, Long> {

    boolean existsByShopIdAndWaNumber(Long shopId, String waNumber);

    /**
     * The number replied STOP to the firm at {@code at} (when they wrote it; a repeat keeps the latest
     * time). An older row's time is when its STOP came, not when it was written: this one's replaces it.
     */
    @Modifying
    @Query(value = "INSERT INTO whatsapp_opt_outs (shop_id, wa_number, stopped_at, message_time) VALUES (:shopId, :waNumber, :at, true)"
            + " ON CONFLICT (shop_id, wa_number) DO UPDATE SET stopped_at = CASE WHEN whatsapp_opt_outs.message_time"
            + " THEN GREATEST(whatsapp_opt_outs.stopped_at, EXCLUDED.stopped_at) ELSE EXCLUDED.stopped_at END, message_time = true",
            nativeQuery = true)
    int stop(@Param("shopId") Long shopId, @Param("waNumber") String waNumber, @Param("at") java.time.Instant at);

    /**
     * The number replied START at {@code at}: a STOP they wrote after it stands (its webhook came first).
     * An older row (its time is when the STOP came, maybe after this START was written) goes, as before.
     */
    @Modifying
    @Query(value = "DELETE FROM whatsapp_opt_outs WHERE shop_id = :shopId AND wa_number = :waNumber"
            + " AND (stopped_at <= :at OR NOT message_time)",
            nativeQuery = true)
    int start(@Param("shopId") Long shopId, @Param("waNumber") String waNumber, @Param("at") java.time.Instant at);
}
