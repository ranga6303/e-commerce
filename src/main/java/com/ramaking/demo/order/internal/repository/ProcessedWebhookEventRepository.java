package com.ramaking.demo.order.internal.repository;

import com.ramaking.demo.order.internal.entity.ProcessedWebhookEvent;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.UUID;

public interface ProcessedWebhookEventRepository extends JpaRepository<ProcessedWebhookEvent, UUID> {

    @Modifying
    @Query(value = "INSERT INTO processed_webhook_events "
            + "(id, provider, event_id, payment_id, event_type, received_at) "
            + "VALUES (:id, :provider, :eventId, :paymentId, :eventType, :receivedAt) "
            + "ON DUPLICATE KEY UPDATE event_id = event_id", nativeQuery = true)
    int registerIfNew(@Param("id") byte[] id,
                      @Param("provider") String provider,
                      @Param("eventId") String eventId,
                      @Param("paymentId") byte[] paymentId,
                      @Param("eventType") String eventType,
                      @Param("receivedAt") Instant receivedAt);

    @Modifying
    @Query("update ProcessedWebhookEvent e set e.processedAt = :processedAt, "
            + "e.processingOutcome = :outcome where e.id = :id")
    int markProcessed(@Param("id") UUID id,
                      @Param("processedAt") Instant processedAt,
                      @Param("outcome") String outcome);
}
