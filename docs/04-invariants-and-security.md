# 04 — Business Invariants, Security & Background Jobs

Implementation package root: `com.ramaking.demo`.

## 1. The 7 Non-Negotiable Business Invariants
1. **Order Total Integrity:** `OrderService` calculates `totalInPaise` strictly from live `products.price_in_paise * quantity` in MySQL—never from client payloads.
2. **Payment Amount Match:** `RazorpayAdapter` creates the gateway order with `order.totalInPaise`, and `PaymentService` asserts `webhookAmount == payment.amountInPaise` before capturing.
3. **Non-Negative Stock:** `StockService.reserveStock()` executes atomic SQL (`UPDATE products SET stock_quantity = stock_quantity - :qty WHERE id = :id AND is_active = TRUE AND stock_quantity >= :qty`). Zero rows updated throws `InsufficientStockException`.
4. **Domain State Guard:** `Order.status` has no public setter. Only `markPaid()`, `markFailed()`, and `cancel()` mutate state after validating current status.
5. **Raw-Body HMAC Verification:** `RazorpayWebhookController` reads raw `byte[]` body and `X-Razorpay-Signature` + `x-razorpay-event-id` headers. `RazorpayAdapter` computes `HMAC-SHA256(rawBody, RAZORPAY_WEBHOOK_SECRET)` using constant-time `MessageDigest.isEqual()`.
6. **Checkout Idempotency:** `OrderService` checks `UNIQUE(customer_id, idempotency_key)` before reserving stock or calling Razorpay. Duplicate keys return the existing `PENDING_PAYMENT` order details.
7. **Webhook Deduplication & Locking:** `PaymentService` locks the `payments` row via `@Lock(LockModeType.PESSIMISTIC_WRITE)` (`SELECT ... FOR UPDATE`) and exits idempotently (`HTTP 200`) if `status == CAPTURED` or `razorpay_event_id` already exists.

## 2. Stale Pending Order Cleanup Job (`StaleOrderCleanupJob`)
* Runs every **5 minutes** (`@Scheduled(fixedDelay = 300_000)`).
* Queries up to 50 expired orders (`status = 'PENDING_PAYMENT' AND created_at < NOW() - INTERVAL 30 MINUTE`) using `FOR UPDATE SKIP LOCKED`.
* For each expired order: calls `order.cancel()`, `payment.markFailed()`, and `stockService.releaseStock()` inside a transaction.

## 3. Razorpay Webhook Security & Local Sandbox Testing
* **Spring Security Permit:** `/api/v1/webhooks/razorpay` MUST be permitted without JWT authentication (`permitAll()`), because Razorpay calls it server-to-server using `X-Razorpay-Signature` HMAC verification instead of a user JWT.
* **CSRF Disabled:** Disable CSRF on `/api/v1/**` since the API is stateless JWT + HMAC webhook-based.
* **Local Tunneling:** When testing real Razorpay Sandbox webhooks locally, expose port `8080` using `ngrok http 8080` (or Cloudflare Tunnel) and register `https://<tunnel-url>/api/v1/webhooks/razorpay` in the Razorpay Test Mode Dashboard.
