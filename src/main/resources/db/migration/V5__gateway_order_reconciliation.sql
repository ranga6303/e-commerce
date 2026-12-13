ALTER TABLE payments
    ADD COLUMN gateway_receipt VARCHAR(40),
    ADD COLUMN gateway_operation_started_at DATETIME(6),
    ADD COLUMN gateway_reconciliation_deadline DATETIME(6),
    ADD INDEX idx_payments_gateway_reconciliation (status, gateway_reconciliation_deadline);
