package com.server.repository;

import com.server.model.WhatsAppMessage;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

public interface WhatsAppMessageRepository extends JpaRepository<WhatsAppMessage, Long> {

    List<WhatsAppMessage> findByBillIdAndShopIdOrderByCreatedAtDescIdDesc(Long billId, Long shopId);

    Optional<WhatsAppMessage> findByWaMessageId(String waMessageId);

    /** Row lock for a status webhook, so two statuses of one message (READ and DELIVERED) take turns. */
    @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT m FROM WhatsAppMessage m WHERE m.waMessageId = :waMessageId")
    Optional<WhatsAppMessage> findByWaMessageIdForUpdate(@Param("waMessageId") String waMessageId);

    /** Takes a queued row to send it now: 1 = this caller sends it, 0 = someone else is, or it isn't due. */
    @Modifying
    @Query(value = """
            UPDATE whatsapp_messages SET status = 'SENDING', attempts = attempts + 1, updated_at = now()
             WHERE id = :id AND status = 'QUEUED' AND (next_attempt_at IS NULL OR next_attempt_at <= :now)
            """, nativeQuery = true)
    int take(@Param("id") Long id, @Param("now") Instant now);

    /**
     * Queued rows due now, firms taking turns: each firm's oldest first, then each one's second...
     * at most {@code perFirm} a firm. Rows: message id, firm id.
     */
    @Query(value = """
            SELECT id, shop_id FROM (
                SELECT id, shop_id, row_number() OVER (PARTITION BY shop_id ORDER BY id) AS turn
                  FROM whatsapp_messages
                 WHERE status = 'QUEUED' AND (next_attempt_at IS NULL OR next_attempt_at <= :now)
            ) due
             WHERE turn <= :perFirm
             ORDER BY turn, id
             LIMIT :max
            """, nativeQuery = true)
    List<Object[]> findDueInTurn(@Param("now") Instant now, @Param("perFirm") int perFirm, @Param("max") int max);

    /** How many sends the firm has waiting. */
    @Query(value = "SELECT COUNT(*) FROM whatsapp_messages WHERE shop_id = :shopId AND status = 'QUEUED'", nativeQuery = true)
    long countQueued(@Param("shopId") Long shopId);

    /** Sends by hand of a bill since a time. */
    @Query(value = "SELECT COUNT(*) FROM whatsapp_messages WHERE bill_id = :billId AND shop_id = :shopId AND NOT auto AND created_at >= :since",
            nativeQuery = true)
    long countManualForBill(@Param("billId") Long billId, @Param("shopId") Long shopId, @Param("since") Instant since);

    /** Sends by hand in a firm since a time. */
    @Query(value = "SELECT COUNT(*) FROM whatsapp_messages WHERE shop_id = :shopId AND NOT auto AND created_at >= :since", nativeQuery = true)
    long countManualForFirm(@Param("shopId") Long shopId, @Param("since") Instant since);

    /** Another automatic send of the bill stands (uk_whatsapp_messages_auto allows one that hasn't failed). */
    @Query(value = "SELECT EXISTS (SELECT 1 FROM whatsapp_messages WHERE bill_id = :billId AND auto AND status <> 'FAILED' AND id <> :id)",
            nativeQuery = true)
    boolean otherAutoStands(@Param("billId") Long billId, @Param("id") Long id);

    /**
     * Rows left SENDING: a server that stopped mid-send, or a send whose answer from Meta was lost
     * and no status webhook named since. Not sent again (it may have gone): marked failed.
     */
    @Modifying
    @Query(value = """
            UPDATE whatsapp_messages SET status = 'FAILED', failed_at = now(), updated_at = now(),
                   error_text = 'WhatsApp didn''t confirm this send. Check the customer''s chat, then send again if it isn''t there.'
             WHERE status = 'SENDING' AND updated_at < :before
            """, nativeQuery = true)
    int failStuck(@Param("before") Instant before);

    /** The customer's recent bills that were never sent on WhatsApp (or only failed): for "Send my bills". */
    @Query(value = """
            SELECT b.id FROM bills b
             WHERE b.shop_id = :shopId AND b.customer_id = :customerId AND b.status = 'ACTIVE' AND b.created_at >= :since
               AND NOT EXISTS (SELECT 1 FROM whatsapp_messages m WHERE m.bill_id = b.id AND m.status <> 'FAILED')
             ORDER BY b.created_at DESC, b.id DESC
             LIMIT :max
            """, nativeQuery = true)
    List<Long> findUnsentBills(@Param("shopId") Long shopId, @Param("customerId") Long customerId,
                               @Param("since") Instant since, @Param("max") int max);

    /** This month's messages for a firm: kind, status, pricing type, count. */
    @Query(value = """
            SELECT COALESCE(kind, '') AS kind, status, COALESCE(pricing_type, '') AS pricing, COUNT(*) AS n
              FROM whatsapp_messages
             WHERE shop_id = :shopId AND created_at >= :since
             GROUP BY 1, 2, 3
            """, nativeQuery = true)
    List<Object[]> countSince(@Param("shopId") Long shopId, @Param("since") Instant since);

    /** Free-form messages delivered from a number since a time (Meta's 1,000 free a month are per number). */
    @Query(value = """
            SELECT COUNT(*) FROM whatsapp_messages
             WHERE phone_number_id = :phoneNumberId AND kind = 'DOCUMENT' AND status IN ('SENT', 'DELIVERED', 'READ')
               AND created_at >= :since
            """, nativeQuery = true)
    long countFreeFormSince(@Param("phoneNumberId") String phoneNumberId, @Param("since") Instant since);
}
