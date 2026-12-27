# 05 — REST API Contracts, Errors & Cross-Module Interfaces

All Java API contracts are under the root package `com.ramaking.demo` (for example, `com.ramaking.demo.order.api.OrderPaidEvent`).

## 1. Cross-Module Java `api/` Interfaces (Spring Modulith Contracts)
* **`com.ramaking.demo.customer.api`:**
    * `record CustomerInfo(UUID id, String name, String email, String defaultAddress)`
    * `interface CustomerLookupService { Optional<CustomerInfo> findById(UUID customerId); }`
* **`com.ramaking.demo.catalog.api`:**
    * `record ProductSnapshot(UUID id, String title, long priceInPaise, int stockQuantity, boolean isActive)`
    * `interface ProductCatalogService { Map<UUID, ProductSnapshot> getProductSnapshots(Set<UUID> productIds); }`
    * `interface StockService { void reserveStock(Map<UUID, Integer> productQuantities); void releaseStock(Map<UUID, Integer> productQuantities); }`
* **`com.ramaking.demo.cart.api`:**
    * `record CartItemDto(UUID productId, String title, long unitPriceInPaise, int quantity, long subtotalInPaise)`
    * `record CartSummaryDto(UUID cartId, List<CartItemDto> items, long totalInPaise)`
    * `interface CartService { CartSummaryDto getCart(UUID customerId); }`
* **`com.ramaking.demo.order.api`:**
    * `record OrderPaidEvent(UUID orderId, UUID customerId, long totalInPaise, Instant occurredAt)`

## 2. REST Endpoints (`/api/v1`)
* `POST /api/v1/auth/register` -> `201 Created` `{ "token": null, "customerId": "...", "verificationRequired": true }`; an existing or concurrently duplicated email receives the same status and generic shape with a null `customerId`
* `POST /api/v1/auth/login` -> `200 OK` `{ "token": "...", "customerId": "..." }`
* `GET /api/v1/products?cursor={base64}&limit=20` -> `200 OK` `CursorPage<ProductResponse>`
* `GET /api/v1/products/{id}` -> `200 OK` `ProductResponse`
* `GET /api/v1/cart` -> `200 OK` `CartSummaryDto` (Requires JWT)
* `POST /api/v1/cart/items` `{ "productId": "uuid", "quantity": 2 }` -> `200 OK` `CartSummaryDto`
* `PUT /api/v1/cart/items/{productId}` `{ "quantity": 2 }` -> `200 OK` `CartSummaryDto` (replaces the existing quantity; requires JWT)
* `DELETE /api/v1/cart/items/{productId}` -> `204 No Content`
* `POST /api/v1/checkout` (Headers: `Authorization: Bearer ...`, `Idempotency-Key: <uuid>`) `{ "shippingAddress": "..." }` -> `201 Created` `{ "orderId": "uuid", "razorpayOrderId": "order_xxx", "amountInPaise": 499900, "currency": "INR", "razorpayKeyId": "rzp_test_xxx" }`
* `GET /api/v1/orders?cursor={base64}&limit=10` -> `200 OK` `CursorPage<OrderResponse>`
* `POST /api/v1/webhooks/razorpay` (Public endpoint, verified via `X-Razorpay-Signature` + `x-razorpay-event-id`) -> `200 OK`. Valid duplicate events are acknowledged after the existing `(provider, event_id)` record is found; valid late captures return `200 OK` only after reconciliation state is committed.

## 3. Standard RFC 7807 `ProblemDetail` Error Statuses
* `400 Bad Request` — Validation errors, empty cart, missing `Idempotency-Key`
* `401 Unauthorized` — Invalid JWT or invalid `X-Razorpay-Signature`
* `404 Not Found` — Product or Order not found
* `409 Conflict` — Insufficient stock (`INSUFFICIENT_STOCK`) or illegal order state transition
* `429 Too Many Requests` — Bucket4j rate limit exceeded
* `405 Method Not Allowed` — Unsupported HTTP method (`METHOD_NOT_ALLOWED`)
* `415 Unsupported Media Type` — Unsupported request content type (`UNSUPPORTED_MEDIA_TYPE`)
* `502 Bad Gateway` — Razorpay upstream order creation failure (triggers stock release)

Rate-limit identity is the client IP for public product catalog requests and the authenticated principal name for checkout requests. Buckets are stored in Redis and use the configured refill period; Redis is required at application startup. Scheduled cleanup and reconciliation use the production intervals configured by `app.scheduling.*`; the test-only scheduler integration context overrides those intervals and shuts down its scheduler tasks after verification.

Refresh rotation is row-serialized. One simultaneous request using a valid refresh token succeeds; a second request using that already-consumed token is replay detection and revokes the customer's active session family. Access-token revocation is durable in `auth_sessions`; Redis is a fast distributed cache, not the authority, so Redis loss fails closed through the MySQL marker. Cookie-backed state-changing requests validate `Origin` against `app.authentication.trusted-origins` when the header is present.
