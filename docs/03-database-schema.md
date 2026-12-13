# 03 — MySQL 8.4 Database Schema & Admin SQL Guide

The application owning this schema uses the root package `com.ramaking.demo`.

## 1. Core MySQL 8.4 Conventions
* Engine: `InnoDB`, Charset: `utf8mb4`, Collation: `utf8mb4_0900_ai_ci`.
* Primary & Foreign Keys: `BINARY(16)` storing UUIDv4/UUIDv7 bytes (`UUID_TO_BIN` / `BIN_TO_UUID`).
* Monetary Columns: `BIGINT NOT NULL` storing INR **paise** (`₹100.00 = 10000`).
* Timestamps: `DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6)`.

## 2. Tables & Constraints (`V1__init_schema.sql`)
1. `customers` (`id BINARY(16) PK`, `name`, `email UNIQUE`, `password_hash`, `default_address`, `created_at`)
2. `products` (`id BINARY(16) PK`, `title`, `description`, `price_in_paise BIGINT CHECK (> 0)`, `stock_quantity INT CHECK (>= 0)`, `is_active BOOLEAN`, `created_at`)
    * Index: `idx_products_active_cursor (is_active, created_at DESC, id DESC)`
3. `shopping_carts` (`id BINARY(16) PK`, `customer_id BINARY(16) UNIQUE FK`, `updated_at`)
4. `cart_items` (`id BINARY(16) PK`, `cart_id BINARY(16) FK`, `product_id BINARY(16) FK`, `quantity INT CHECK (> 0)`, `UNIQUE(cart_id, product_id)`)
5. `orders` (`id BINARY(16) PK`, `customer_id BINARY(16) FK`, `total_in_paise BIGINT CHECK (> 0)`, `shipping_address_snapshot TEXT`, `idempotency_key VARCHAR(100)`, `status VARCHAR(30)`, `created_at`, `UNIQUE(customer_id, idempotency_key)`)
    * Index: `idx_orders_customer_cursor (customer_id, created_at DESC, id DESC)`
    * Index: `idx_orders_status_created (status, created_at)` (for 30-min stale order cleanup)
6. `order_items` (`id BINARY(16) PK`, `order_id BINARY(16) FK`, `product_id BINARY(16) FK`, `product_title_snapshot VARCHAR(200)`, `quantity INT CHECK (> 0)`, `price_at_purchase_in_paise BIGINT CHECK (> 0)`)
    * Index: `idx_order_items_order (order_id)`
7. `payments` (`id BINARY(16) PK`, `order_id BINARY(16) UNIQUE FK`, `razorpay_order_id VARCHAR(100) UNIQUE`, `razorpay_payment_id VARCHAR(100) UNIQUE`, legacy `razorpay_event_id VARCHAR(100) UNIQUE`, `amount_in_paise BIGINT CHECK (> 0)`, `status VARCHAR(40)`, `created_at`, `updated_at`). The legacy event column is retained for compatibility.
8. `processed_webhook_events` (`id BINARY(16) PK`, `provider VARCHAR(30)`, `event_id VARCHAR(100)`, `payment_id BINARY(16) FK`, `event_type VARCHAR(80)`, `received_at`, `processed_at`, `processing_outcome VARCHAR(80)`, unique `(provider, event_id)`). V4 backfills the latest legacy event ID from each payment as `LEGACY`.
9. V5 adds durable gateway-order reconciliation metadata to `payments`: `gateway_receipt VARCHAR(40)`, `gateway_operation_started_at`, and `gateway_reconciliation_deadline`. These fields support ambiguous Razorpay order creation handling without changing V1–V4.

## 3. Direct MySQL Admin Cheat Sheet (No Admin UI)
* **Add Product:** `INSERT INTO products (id, title, description, price_in_paise, stock_quantity, is_active) VALUES (UUID_TO_BIN(UUID()), 'Mechanical Keyboard', 'Tactile switches', 499900, 25, TRUE);`
* **Restock Safely:** `UPDATE products SET stock_quantity = stock_quantity + 10 WHERE id = UUID_TO_BIN('...');`
* **Retire Product:** `UPDATE products SET is_active = FALSE WHERE id = UUID_TO_BIN('...');`
* **Mark Shipped:** `UPDATE orders SET status = 'SHIPPED' WHERE id = UUID_TO_BIN('...') AND status = 'PAID';`
