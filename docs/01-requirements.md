# 01 — Functional & Non-Functional Requirements

Implementation package root: `com.ramaking.demo`.

## 1. Scope & Actors
* **Primary Actor:** `Customer` (authenticated via stateless JWT).
* **Secondary Actor:** `Razorpay` (payment gateway operating in Sandbox/Test Mode).
* **Out of Scope:** Admin UI/APIs (managed directly in MySQL 8.4), product reviews, discount coupons, multi-currency support (INR paise only).

## 2. Functional Requirements
* **FR-01 (Customer Auth):** Customers can register (`POST /api/v1/auth/register`) and log in (`POST /api/v1/auth/login`) using email and BCrypt-hashed password to receive a JWT access token.
* **FR-02 (Catalog Browsing):** Customers can browse active products (`is_active = TRUE`) using cursor-based pagination (`GET /api/v1/products`) and fetch single product details (`GET /api/v1/products/{id}`).
* **FR-03 (Shopping Cart):** Each customer has one persistent shopping cart (`GET /api/v1/cart`). Customers can add items, update quantities, or remove items (`POST/PUT/DELETE /api/v1/cart/items`).
* **FR-04 (Idempotent Checkout & Stock Reservation):** Customers initiate checkout (`POST /api/v1/checkout`) with a required `Idempotency-Key` header. The system validates active stock, atomically reserves stock in MySQL 8.4, persists `Order` (`PENDING_PAYMENT`), `OrderItem` snapshots, and `Payment`, and creates a Razorpay order.
* **FR-05 (Razorpay Failure Compensation):** If Razorpay order creation fails after Resilience4j retries, a compensating transaction marks `Order` as `CANCELLED` and releases reserved stock.
* **FR-06 (Verified Payment Webhook):** `POST /api/v1/webhooks/razorpay` verifies raw-body HMAC-SHA256 signature, deduplicates by `x-razorpay-event-id`, locks the payment row (`FOR UPDATE`), transitions `Payment -> CAPTURED` and `Order -> PAID`, and emits `OrderPaidEvent` via Outbox.
* **FR-07 (Post-Commit Cart Cleanup & Order History):** Upon `OrderPaidEvent` commit, `cart` clears the customer's cart asynchronously. Customers can view past orders (`GET /api/v1/orders`).

## 3. Non-Functional Requirements
* **NFR-01 (Concurrency):** Zero overselling under concurrent checkouts via atomic `UPDATE products SET stock_quantity = stock_quantity - :qty WHERE id = :id AND stock_quantity >= :qty`.
* **NFR-02 (Rate Limiting):** Token bucket via Bucket4j + Redis: 100 req/min per IP on catalog, 5 req/min per user on `/api/v1/checkout`.
* **NFR-03 (Caching):** Product detail reads cached in Redis with a **120-second TTL** (short TTL ensures direct DB price/title updates propagate automatically). Stock checks during checkout bypass cache and read MySQL directly.
* **NFR-04 (Observability):** Structured JSON logs with OpenTelemetry `traceId` and `spanId`.
