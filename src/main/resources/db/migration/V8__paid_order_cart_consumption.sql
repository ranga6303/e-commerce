CREATE TABLE paid_order_cart_consumption (
    order_id BINARY(16) PRIMARY KEY,
    customer_id BINARY(16) NOT NULL,
    created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    CONSTRAINT fk_paid_order_cart_consumption_order FOREIGN KEY (order_id) REFERENCES orders(id),
    CONSTRAINT fk_paid_order_cart_consumption_customer FOREIGN KEY (customer_id) REFERENCES customers(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
