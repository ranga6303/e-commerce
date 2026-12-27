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
* `POST /api/v1/auth/register` returns 201 with `verificationRequired=true`. A new registration returns a customer ID. A duplicate returns a null ID, so the body can reveal registration status.
* `POST /api/v1/auth/verify-email` consumes a single-use token. `POST /api/v1/auth/verification/resend` accepts an email address. Both return 200 on success.
* `POST /api/v1/auth/login` -> `200 OK` `{ "token": "...", "customerId": "..." }`
* `POST /api/v1/auth/refresh` rotates the refresh cookie or supplied `refreshToken`, returns a new access JWT and replaces the cookie. Login and refresh default to Secure, HttpOnly, SameSite=Strict cookies scoped to `/api/v1/auth`.
* `POST /api/v1/auth/logout` needs the bearer JWT and matching refresh cookie to revoke the current session. `POST /api/v1/auth/logout-all` uses the bearer principal to revoke all device sessions. Both clear the cookie.
* `POST /api/v1/auth/forgot-password` accepts an email and returns 200 for known and unknown addresses. `POST /api/v1/auth/reset-password` accepts `token` and `password`, consumes the token and revokes existing sessions. Invalid, expired or consumed tokens return 401.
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

Serialize refresh requests per device. Concurrent use produces one 200 and one 401. The second use commits revocation of that family in MySQL, including the winning replacement credentials. Sign in again after replay. Other device families remain valid. Cookie-backed refresh and logout validate a supplied `Origin` against `app.authentication.trusted-origins`. Access JWTs require a UUID `sid`, issuer and audience.

Exhaustion returns 429 with `Retry-After`. Limiter unavailability returns 503 with `RATE_LIMIT_UNAVAILABLE` for protected writes and authentication actions except logout and logout-all. See the [endpoint policy](06-resilience-and-recovery.md#infrastructure-failures).
