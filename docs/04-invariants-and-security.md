# 04 — Business Invariants, Security & Background Jobs

Implementation package root: `com.ramaking.demo`.

## 1. The 7 Non-Negotiable Business Invariants
1. **Order Total Integrity:** `OrderService` calculates `totalInPaise` strictly from live `products.price_in_paise * quantity` in MySQL—never from client payloads.
2. **Payment Amount Match:** `RazorpayAdapter` creates the gateway order with `order.totalInPaise`, and `PaymentService` asserts `webhookAmount == payment.amountInPaise` before capturing.
3. **Non-Negative Stock:** `StockService.reserveStock()` executes atomic SQL (`UPDATE products SET stock_quantity = stock_quantity - :qty WHERE id = :id AND is_active = TRUE AND stock_quantity >= :qty`). Zero rows updated throws `InsufficientStockException`.
4. **Domain State Guard:** `Order.status` has no public setter. Only `markPaid()`, `markFailed()`, and `cancel()` mutate state after validating current status.
5. **Raw-Body HMAC Verification:** `RazorpayWebhookController` reads raw `byte[]` body and `X-Razorpay-Signature` + `x-razorpay-event-id` headers. `RazorpayAdapter` computes `HMAC-SHA256(rawBody, RAZORPAY_WEBHOOK_SECRET)` using constant-time `MessageDigest.isEqual()`.
6. **Checkout Idempotency:** `OrderService` checks `UNIQUE(customer_id, idempotency_key)` before reserving stock or calling Razorpay. Duplicate keys return the existing `PENDING_PAYMENT` order details.
7. **Webhook Deduplication & Locking:** After raw-body signature verification, `PaymentService` atomically registers `(RAZORPAY, event_id)` in `processed_webhook_events`. A duplicate registration returns idempotently (`HTTP 200`) without throwing a duplicate-key exception. State processing acquires locks in `Order -> Payment -> Product inventory` order.
8. **Late Capture Reconciliation:** A capture for `PENDING_PAYMENT` transitions the order to `PAID` and publishes `OrderPaidEvent`. A capture for `CANCELLED` leaves the order cancelled, persists payment capture as `CAPTURED_REQUIRES_RECONCILIATION`, and does not publish `OrderPaidEvent`. Automatic refunds are deferred.

## 2. Stale Pending Order Cleanup Job (`StaleOrderCleanupJob`)
* Runs every **5 minutes** (`@Scheduled(fixedDelay = 300_000)`).
* Queries up to 50 expired orders (`status = 'PENDING_PAYMENT' AND created_at < NOW() - INTERVAL 30 MINUTE`).
* Delegates each order through a separate Spring bean with `@Transactional(REQUIRES_NEW)`. It locks Order, then Payment, then releases Product inventory; one failed cancellation cannot roll back other orders.
* The non-transactional coordinator catches and logs each failed order with its `orderId` and exception, then continues the current batch. Because the worker transaction has already rolled back, the failed order remains `PENDING_PAYMENT` and is eligible for a later scheduled retry; there are no immediate retry loops.

## 3. Razorpay Webhook Security & Local Sandbox Testing
* **Spring Security Permit:** `/api/v1/webhooks/razorpay` MUST be permitted without JWT authentication (`permitAll()`), because Razorpay calls it server-to-server using `X-Razorpay-Signature` HMAC verification instead of a user JWT.
* **CSRF Disabled:** Disable CSRF on `/api/v1/**` since the API is stateless JWT + HMAC webhook-based.
* **Actuator Exposure:** `/actuator/health` is public for liveness checks; all other exposed Actuator endpoints require the deployment-only `ACTUATOR_TOKEN` in `X-Operational-Token`, independent of customer JWTs.
* **Local Tunneling:** When testing real Razorpay Sandbox webhooks locally, expose port `8080` using `ngrok http 8080` (or Cloudflare Tunnel) and register `https://<tunnel-url>/api/v1/webhooks/razorpay` in the Razorpay Test Mode Dashboard.

### P2 implementation review

`ProcessedWebhookEventRepository.registerIfNew` uses Spring Data JPA with MySQL `INSERT ... ON DUPLICATE KEY UPDATE event_id = event_id` and interprets an affected-row count of `0` as a duplicate. Production and test Hikari pools explicitly set Connector/J `useAffectedRows=true`: a direct MySQL 8.4 integration test verifies `1` for insertion and `0` for the no-op duplicate update. With `useAffectedRows=false`, Connector/J requests matched-row semantics and an unchanged duplicate update can incorrectly report `1`. The unique `(provider, event_id)` constraint remains authoritative under concurrent delivery. Unlike `INSERT IGNORE`, unrelated type, foreign-key, constraint, and database errors propagate and mark the enclosing webhook transaction for rollback. Signature verification occurs before registration; registration then runs in the same transaction as the order and payment state changes. The transaction acquires locks in Order -> Payment -> Product inventory order, with event registration after the order/payment locks and before any required inventory mutation. A genuine duplicate returns HTTP 200 without reapplying state; a persistence failure rolls back and permits a legitimate retry. Historical V4 records remain unchanged.

## 4. Checkout Gateway Timeout Policy (P4)

* Production Razorpay settings are centralized under `app.razorpay`: a 10-second per-attempt operation/TimeLimiter, 2-second HTTP connect timeout, 9-second HTTP read/write timeout, and no automatic create retries.
* The checkout coordinator waits for the derived deadline of `1 x 10s + 1s grace = 11s`; create retries are disabled because the provider outcome may be unknown.
* Transport timeouts, HTTP 5xx responses, and other unknown create outcomes are treated as ambiguous and are not retried. Confirmed 4xx rejections are compensated; unknown outcomes are durably reconciled instead.
* HTTP calls use explicit OkHttp connect/read/write/call bounds. Cancellation is requested on the returned future during compensation, but correctness does not depend on `CompletableFuture.cancel` interrupting the underlying request.

## 5. Ambiguous Razorpay Order Creation (P4.2)

Razorpay's Orders API documents `receipt` as a unique value and states that reusing a receipt is treated as an idempotency key. The service sends the stable internal order UUID as the receipt, within Razorpay's 40-character limit. Because the documented create API does not provide a general idempotency header, and a timeout or HTTP 5xx can occur after the provider accepted the request, automatic retries for order creation are disabled.

Before the external call, the payment is durably moved to `GATEWAY_ORDER_PENDING` with its receipt, operation start time, and reconciliation deadline. Confirmed 4xx rejection transitions through normal compensation to `FAILED` and releases stock once. A successful response returns the payment to `CREATED` with the gateway order ID. Timeouts, transport failures, and HTTP 5xx responses transition to `GATEWAY_ORDER_REQUIRES_RECONCILIATION`; stock remains reserved and repeated checkout requests with the same idempotency key return the existing order without creating another gateway order.

Reconciliation calls the documented Orders list endpoint and matches the returned `receipt` and amount as a best-effort lookup. A matching order is durably attached under the Order -> Payment lock sequence. An empty, incomplete, or paginated list is not authoritative absence, so it never compensates the order. After the deadline, an inconclusive record moves to `GATEWAY_ORDER_MANUAL_REVIEW`; stock remains reserved until an operator verifies the provider outcome and invokes the appropriate controlled operational resolution. No refund or second create is attempted. Operations must use Razorpay Dashboard/API evidence and the stored receipt before manually attaching a gateway order or compensating an order. Late payment webhooks continue to use the existing durable inbox and `CAPTURED_REQUIRES_RECONCILIATION` path.

## 6. Transactional `OrderPaidEvent` delivery (P5.3)

`PaymentService.handleWebhook` publishes `OrderPaidEvent` in the same transaction as the payment and order transition. Spring Modulith persists the publication in `event_publication`; `CartOrderPaidListener` runs asynchronously after commit in a new transaction. A successful listener marks the publication with `completion_date`; normal completion does not itself move the row to `event_publication_archive`. Failed listener transactions leave the publication incomplete, while payment and order state remain committed. Recovery is enabled on application restart by `spring.modulith.republish-outstanding-events-on-restart=true`, and operators/tests can explicitly call `IncompleteEventPublications.resubmitIncompletePublications…`.

The event currently carries only `customerId`, so clearing a cart after payment clears all items present when the listener runs. Requirements do not define whether items added after checkout must survive a delayed or recovered event; item-level preservation is therefore intentionally not inferred or tested as a business rule.

## 7. Catalog cache and cart quantity contract (P5.5/P5.6)

Active product details use the Redis `products` cache with the configured 120-second TTL. Catalog listing remains a live keyset query. There is no write-side cache invalidation path in the current architecture; direct database catalog changes become visible to detail reads after the cached entry expires (or is explicitly evicted operationally). Missing and inactive details return RFC 7807 not-found responses and are not stored as Redis null values.

Cart `POST /api/v1/cart/items/{productId}` retains its additive quantity semantics. `PUT /api/v1/cart/items/{productId}` requires a positive `quantity` and replaces the existing cart-item quantity; repeating the same PUT is idempotent. Cart summaries use the current active product price, and cart operations do not reserve inventory.

## 8. Order history contract (P5.7)

`GET /api/v1/orders` is customer-scoped and uses `(created_at, id)` keyset pagination. The response exposes the existing order-level DTO only: status, amount, currency, gateway reference when available, and creation time. Order-item quantity and purchase-price snapshot data remain persisted in the order aggregate but are not added to this API without a contract change.
