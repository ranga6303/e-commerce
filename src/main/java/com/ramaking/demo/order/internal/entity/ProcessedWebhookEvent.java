package com.ramaking.demo.order.internal.entity;

import com.ramaking.demo.common.persistence.BinaryUuidConverter;
import jakarta.persistence.Column;
import jakarta.persistence.Convert;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "processed_webhook_events",
        uniqueConstraints = @UniqueConstraint(name = "uk_processed_webhook_provider_event",
                columnNames = {"provider", "event_id"}))
public class ProcessedWebhookEvent {

    @Id
    @Convert(converter = BinaryUuidConverter.class)
    @Column(nullable = false, updatable = false, columnDefinition = "BINARY(16)")
    private UUID id;

    @Column(nullable = false, length = 30)
    private String provider;

    @Column(name = "event_id", nullable = false, length = 100)
    private String eventId;

    @Convert(converter = BinaryUuidConverter.class)
    @Column(name = "payment_id", nullable = false, columnDefinition = "BINARY(16)")
    private UUID paymentId;

    @Column(name = "event_type", nullable = false, length = 80)
    private String eventType;

    @Column(name = "received_at", nullable = false)
    private Instant receivedAt;

    @Column(name = "processed_at")
    private Instant processedAt;

    @Column(name = "processing_outcome", length = 80)
    private String processingOutcome;

    protected ProcessedWebhookEvent() {
    }
}
