CREATE TABLE processed_webhook_events (
    id BINARY(16) PRIMARY KEY,
    provider VARCHAR(30) NOT NULL,
    event_id VARCHAR(100) NOT NULL,
    payment_id BINARY(16) NOT NULL,
    event_type VARCHAR(80) NOT NULL,
    received_at DATETIME(6) NOT NULL,
    processed_at DATETIME(6),
    processing_outcome VARCHAR(80),
    CONSTRAINT fk_processed_webhook_payment FOREIGN KEY (payment_id) REFERENCES payments(id),
    CONSTRAINT uk_processed_webhook_provider_event UNIQUE (provider, event_id),
    INDEX idx_processed_webhook_payment (payment_id),
    INDEX idx_processed_webhook_received (received_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

INSERT INTO processed_webhook_events
    (id, provider, event_id, payment_id, event_type, received_at, processed_at, processing_outcome)
SELECT UUID_TO_BIN(UUID()),
       'RAZORPAY',
       p.razorpay_event_id,
       p.id,
       'LEGACY',
       COALESCE(p.updated_at, p.created_at),
       COALESCE(p.updated_at, p.created_at),
       CASE p.status
           WHEN 'CAPTURED' THEN 'CAPTURED'
           WHEN 'CAPTURED_REQUIRES_RECONCILIATION' THEN 'CAPTURED_REQUIRES_RECONCILIATION'
           WHEN 'FAILED' THEN 'FAILED'
           ELSE 'LEGACY'
       END
FROM payments p
WHERE p.razorpay_event_id IS NOT NULL;
