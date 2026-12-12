# AGENTS.md — Engineering Rules & Architectural Guardrails

You are building **Minimal E-Commerce Service**, a production-grade Modular Monolith using **Spring Boot**, **Spring Modulith**, **MySQL 8.4**, **Redis 7**, and **Razorpay Sandbox**.

All production and test code uses the root package `com.ramaking.demo`. The Modulith modules live below that package: `com.ramaking.demo.common`, `com.ramaking.demo.customer`, `com.ramaking.demo.catalog`, `com.ramaking.demo.cart`, `com.ramaking.demo.order`, and `com.ramaking.demo.integration`.

## 1. Pinned Tech Stack & Local Docker Images
* **Language & Runtime:** Java 21 (Virtual Threads enabled: `spring.threads.virtual.enabled=true`)
* **Framework:** Spring Boot 3.4.x, Spring Modulith 1.3.x
* **Persistence:** Spring Data JPA + Hibernate 6 + HikariCP, Flyway (`flyway-core` + `flyway-mysql`), MySQL 8.4
* **Cache & Rate Limiting:** Redis 7.4 (`spring-boot-starter-data-redis`), Bucket4j
* **Resilience & Payments:** Resilience4j (`TimeLimiter`, `Retry`, `CircuitBreaker`), Razorpay Java SDK (`com.razorpay:razorpay-java:1.4.6`)
* **Observability:** Micrometer + OpenTelemetry + Structured JSON Logback
* **Cached Docker Images (Use these exact tags in `docker-compose.yml` & `TestcontainersConfig.java`):**
    * Core (default profile): `mysql:8.4`, `redis:7.4-alpine`
    * Observability (`profiles: ["observability"]`): `otel/opentelemetry-collector:0.165.0`, `jaegertracing/jaeger:2.23.0`, `prom/prometheus:v3.16.0`, `grafana/grafana:13.3.1`

## 2. Strict Non-Negotiable Rules
1. **Spring Modulith Boundaries:** Modules (`customer`, `catalog`, `cart`, `order`) MUST ONLY interact via public `api/` packages or Spring Modulith domain events (`OrderPaidEvent`). Never import `internal/` classes across modules.
2. **MySQL 8.4 Data Types:**
    * All UUID primary/foreign keys MUST be stored as `BINARY(16)` (never `VARCHAR(36)`).
    * All monetary amounts MUST be stored in **paise** as `BIGINT` (`long` in Java). Never use `double` or `float` for money.
3. **No Admin UI:** Product catalog creation, price edits, stock refills, and shipping updates (`PAID -> SHIPPED -> DELIVERED`) happen directly via SQL. Never build admin endpoints.
4. **Pagination:** Always use **Keyset / Cursor Pagination** `(created_at, id) < (:cursorTime, :cursorId)`. Never use `OFFSET`.
5. **Security & Secrets:** Never hardcode Razorpay keys, webhook secrets, or JWT signing keys. Always bind via `@ConfigurationProperties` from environment variables (`RAZORPAY_KEY_ID`, `RAZORPAY_KEY_SECRET`, `RAZORPAY_WEBHOOK_SECRET`, `JWT_SECRET`).
6. **Raw Body Webhook Verification:** Verify Razorpay `X-Razorpay-Signature` using the exact raw `byte[]` HTTP request body before JSON deserialization.
7. **Single-Transaction Outbox:** Update `Payment`, `Order`, and publish `OrderPaidEvent` inside **one** `@Transactional` method so Spring Modulith writes to `event_publication` atomically and fires listeners **only after commit**.

## 3. Definition of Done (Verification Gate)
Before finishing any task, ensure:
* `./mvnw test` passes completely, including `ArchitectureTest.java`.
* All Flyway migrations (`V1`, `V2`, `R__`) run cleanly on MySQL 8.4.
* All responses follow RFC 7807 `ProblemDetail` on errors.
