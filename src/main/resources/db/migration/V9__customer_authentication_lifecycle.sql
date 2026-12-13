ALTER TABLE customers
    ADD COLUMN email_verified BOOLEAN NOT NULL DEFAULT FALSE,
    ADD INDEX idx_customers_email_verified (email_verified);

CREATE TABLE auth_sessions (
    id BINARY(16) PRIMARY KEY,
    customer_id BINARY(16) NOT NULL,
    refresh_token_hash CHAR(64) NOT NULL UNIQUE,
    expires_at DATETIME(6) NOT NULL,
    revoked_at DATETIME(6),
    created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    last_used_at DATETIME(6),
    CONSTRAINT fk_auth_sessions_customer FOREIGN KEY (customer_id) REFERENCES customers(id),
    INDEX idx_auth_sessions_customer (customer_id),
    INDEX idx_auth_sessions_expiry (expires_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE email_verification_tokens (
    id BINARY(16) PRIMARY KEY,
    customer_id BINARY(16) NOT NULL,
    token_hash CHAR(64) NOT NULL UNIQUE,
    expires_at DATETIME(6) NOT NULL,
    consumed_at DATETIME(6),
    created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    CONSTRAINT fk_email_verification_customer FOREIGN KEY (customer_id) REFERENCES customers(id),
    INDEX idx_email_verification_customer (customer_id),
    INDEX idx_email_verification_expiry (expires_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE password_reset_tokens (
    id BINARY(16) PRIMARY KEY,
    customer_id BINARY(16) NOT NULL,
    token_hash CHAR(64) NOT NULL UNIQUE,
    expires_at DATETIME(6) NOT NULL,
    consumed_at DATETIME(6),
    created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    CONSTRAINT fk_password_reset_customer FOREIGN KEY (customer_id) REFERENCES customers(id),
    INDEX idx_password_reset_customer (customer_id),
    INDEX idx_password_reset_expiry (expires_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE email_outbox (
    id BINARY(16) PRIMARY KEY,
    recipient VARCHAR(255) NOT NULL,
    subject VARCHAR(255) NOT NULL,
    body TEXT NOT NULL,
    message_key VARCHAR(120) NOT NULL UNIQUE,
    available_at DATETIME(6) NOT NULL,
    sent_at DATETIME(6),
    attempts INT NOT NULL DEFAULT 0,
    last_error VARCHAR(500),
    created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    INDEX idx_email_outbox_pending (sent_at, available_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
