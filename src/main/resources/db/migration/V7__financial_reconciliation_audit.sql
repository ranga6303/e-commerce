CREATE TABLE financial_reconciliation_audit (
    id BINARY(16) PRIMARY KEY,
    payment_id BINARY(16) NOT NULL,
    idempotency_key VARCHAR(100) NOT NULL,
    operator_id VARCHAR(200) NOT NULL,
    reason TEXT NOT NULL,
    action VARCHAR(60) NOT NULL,
    previous_status VARCHAR(40) NOT NULL,
    resulting_status VARCHAR(40) NOT NULL,
    gateway_order_id VARCHAR(100),
    created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    version BIGINT NOT NULL DEFAULT 0,
    UNIQUE(payment_id, idempotency_key),
    CONSTRAINT fk_reconciliation_audit_payment FOREIGN KEY (payment_id) REFERENCES payments(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
