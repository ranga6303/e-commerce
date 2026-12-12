# 02 — OOAD & UML Blueprint

All modules are rooted at `com.ramaking.demo`; for example, the Razorpay anti-corruption layer is `com.ramaking.demo.integration.razorpay`.

## 1. Spring Modulith Bounded Contexts
* `com.ramaking.demo.common` — Shared kernel (`BaseEntity`, JWT security, Bucket4j rate limit, Redis cache, `IdempotencyKeyFilter`, `CursorPage`, `GlobalExceptionHandler`).
* `com.ramaking.demo.customer` — Customer registration, login, and `api/CustomerLookupService`.
* `com.ramaking.demo.catalog` — Active product catalog queries (`api/ProductCatalogService`) and atomic stock reservation/release (`api/StockService`).
* `com.ramaking.demo.cart` — Shopping cart CRUD (`api/CartService`) and `CartOrderPaidListener`.
* `com.ramaking.demo.order` — Checkout orchestration, `Order` state machine, Razorpay webhook handling, stale order cleanup, and `api/OrderPaidEvent`.
* `com.ramaking.demo.integration.razorpay` — Anti-corruption layer implementing `PaymentGateway` with Resilience4j and raw HMAC-SHA256 verification.

## 2. Order State Machine
* `PENDING_PAYMENT` -> `PAID` (via verified `payment.captured` webhook)
* `PENDING_PAYMENT` -> `CANCELLED` (via `payment.failed` webhook, Razorpay API failure, or 30-minute expiry job — releases reserved stock)
* `PAID` -> `SHIPPED` -> `DELIVERED` (via direct MySQL 8.4 update)
* `PAID` -> `CANCELLED` (via manual refund + direct MySQL 8.4 update)

*(Refer to the finalized Mermaid Use Case, Module, Class, Sequence, and State diagrams established in our design blueprint.)*
