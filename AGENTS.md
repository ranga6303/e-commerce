# AGENTS.md — Engineering Rules & Architectural Guardrails

You are building **Minimal E-Commerce Service**, a production-grade Modular Monolith using **Spring Boot**, **Spring Modulith**, **MySQL 8.4**, **Redis 7**, and **Razorpay Sandbox**.

All production and test code uses the root package `com.ramaking.demo`. The Modulith modules live below that package: `com.ramaking.demo.common`, `com.ramaking.demo.customer`, `com.ramaking.demo.catalog`, `com.ramaking.demo.cart`, `com.ramaking.demo.order`, and `com.ramaking.demo.integration`.

## 1. Pinned Tech Stack & Local Docker Images
* **Language & Runtime:** Java 21 (Virtual Threads enabled: `spring.threads.virtual.enabled=true`)
* **Framework:** Spring Boot 3.5.x, Spring Modulith 1.3.x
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
* All Flyway migrations (`V1` through `V10`, `R__`) run cleanly on MySQL 8.4.

## 4. Stabilization status

* **Phase 1 complete:** stale-order cancellation uses an independent `REQUIRES_NEW` transaction per order; webhook and cleanup state transitions preserve the `Order -> Payment -> Product inventory` lock hierarchy; late captures persist `CAPTURED_REQUIRES_RECONCILIATION` without publishing `OrderPaidEvent`.
* **P2 complete:** webhook event registration is durable in `processed_webhook_events` with a unique `(provider, event_id)` constraint and V4 legacy-event backfill. Automatic refunds, customer registration, JWT logout, timeout reconciliation, and unrelated backlog items remain on hold.
* **Stale cleanup batch continuation complete:** `StaleOrderCleanupJob` logs per-order cancellation failures after the `REQUIRES_NEW` worker transaction rolls back and continues with later candidates. Failed orders remain eligible for the next scheduled run.
* **P2 complete:** webhook registration uses Spring Data JPA `INSERT ... ON DUPLICATE KEY UPDATE` with the V4 unique `(provider, event_id)` constraint as the authoritative deduplication guarantee. Genuine duplicate deliveries return HTTP 200; unrelated persistence failures propagate and roll back event registration together with payment/order changes, allowing legitimate retries.
* **P4 complete:** Razorpay HTTP, TimeLimiter, retry and checkout wait limits are centrally configured; checkout waits through the bounded retry deadline, and ambiguous transport timeouts are excluded from retries because gateway order creation is not assumed idempotent.
* **P4.1/P4.2 complete:** Connector/J `useAffectedRows=true` is explicitly configured for production and test pools so the webhook no-op registration update returns `0` while a new insert returns `1`. Razorpay order creation uses the stable internal order UUID as its unique `receipt`, automatic create retries are disabled, and ambiguous outcomes persist for best-effort reconciliation or manual review; automatic refunds remain on hold. The Razorpay list endpoint is not treated as authoritative absence because it is paginated; inconclusive records move to manual review after the deadline.
* **P5.1/P5.2 verified complete:** Razorpay lookup classification and the webhook HTTP contract are covered with WireMock and MockMvc integration tests using the actual HMAC verifier and Spring Security filter chain. Empty, non-matching, incomplete, paginated, malformed, unavailable, connection/read-timeout, and HTTP-error lookups are never treated as authoritative absence; stable receipt propagation and INR amount/currency validation are covered. Signed webhook success, validation, authentication, duplicate, retry, persistence-failure, and state-transition responses are verified at HTTP level.
* **P5.3 verified complete:** Actual Spring Modulith JPA publication, `@ApplicationModuleListener` after-commit/`REQUIRES_NEW` cart handling, transactional rollback, incomplete-publication failure, explicit republish recovery, completion state, and duplicate-event idempotency are covered with MySQL 8.4 and Redis 7.4 Testcontainers. `republish-outstanding-events-on-restart` is enabled for automatic restart recovery, `IncompleteEventPublications` supports explicit recovery, and V8 adds an atomic per-order cart-consumption guard for concurrent resubmission.
* **P5.4 verified complete:** Checkout idempotency races, gateway rejection/mismatch compensation, unresolved reconciliation reuse, deterministic multi-product stock locking, exact/excess/inactive/zero-stock behavior, partial-reservation rollback, concurrent inventory contention, and checkout HTTP authentication/validation/RFC7807 contracts are covered with MySQL 8.4 and Redis 7.4 Testcontainers. Checkout now validates gateway amount/currency before attaching the gateway order, and concurrent unique-key races re-read the committed idempotent order. No post-checkout cart-clearing semantics were changed; item-level behavior remains an explicit business-rule gap.
* **P5.5 verified complete:** Public catalog listing/detail, keyset first/intermediate/final/empty pages, cursor and limit validation, active-product filtering, Redis detail-cache hits/misses, the configured 120-second TTL, expiry visibility for direct database changes, and RFC 7807 not-found responses are covered with real MySQL 8.4 and Redis 7.4 Testcontainers. Catalog listing is not cached and no invalidation mechanism is claimed; TTL is the existing consistency boundary.
* **P5.6 verified complete:** Cart lifecycle, additive POST behavior, customer isolation, validation, removal, totals, live product pricing, and authenticated HTTP contracts are covered. `PUT /api/v1/cart/items/{productId}` now replaces an existing quantity and is idempotent for repeated requests; positive quantities are required and missing items return RFC 7807 not-found responses. Cart operations do not reserve inventory.
* **P5.7 verified complete:** Order-history HTTP retrieval, customer isolation, keyset pagination including tied timestamps, empty results, cursor/limit validation, authentication, status/payment representation, and persisted historical item-price snapshots are covered. The existing `OrderDto` API does not expose order-item quantities or snapshots, so those fields are verified at the repository boundary rather than invented into the HTTP contract.
* **Batch B complete:** Full-suite test isolation is deterministic. Test cleanup waits for all Spring Modulith event publications to complete, deletes fixtures in foreign-key dependency order, and disables scheduled triggers only under the test profile; direct scheduled-job regression tests remain enabled by explicit invocation. Targeted integration tests and three consecutive full Maven suites pass with zero failures and zero errors.
* **Batch B.1 CI complete:** `.github/workflows/ci.yml` runs `./mvnw -B -ntp verify` once on Ubuntu 24.04 with Temurin JDK 25, Docker/Testcontainers, Maven caching, least-privilege permissions, cancellation of superseded runs, test-report artifacts, and a local-only Docker image build. The local equivalent and artifact/diagnostic guidance are documented in `README.md`; no image is published and no CI/CD deployment is configured.
* **Batch C complete (P5.8/P5.9):** Redis-backed Bucket4j limits, concurrent bucket atomicity, refill recovery, identity separation, sanitized RFC 7807 validation/method/media-type errors, trace IDs, and Redis startup-failure policy are covered by real MySQL/Redis integration tests. Scheduled stale-order cleanup and gateway reconciliation are covered through a dedicated scheduler-enabled integration context; normal tests keep scheduling disabled, and the dedicated context stops its scheduler tasks after execution. Cleanup preserves non-expired/paid/cancelled orders, releases stock once, respects the 50-item batch boundary, continues after per-order failure, and preserves manual-review orders and reserved inventory. Production defaults remain unchanged; no automatic refunds were introduced.
* **Batch D complete (P5.10/P5.11/P5.12):** Flyway V1–V5 and repeatable migrations are exercised against real MySQL 8.4 from empty, V1, and V2 schemas, including historical-record preservation, checksum validation, repeatability, V3/V4/V5 compatibility, constraints, indexes, and current-entity compatibility. JaCoCo 0.8.14 collects combined unit/integration coverage in the single Maven test execution and publishes HTML/XML reports locally and through CI without thresholds or exclusions. Focused common-contract tests cover rate-limit configuration, request paths, RFC 7807 safety, JWT boundaries, and idempotency validation. Final verification passed 111 tests with architecture and Flyway checks plus the Batch D Docker build.
* **Batch E complete (E.1–E.6):** Confirmed checkout compensation failures now persist `COMPENSATION_REQUIRES_RECONCILIATION`, retry stock restoration in a new transaction through idempotent checkout or the scheduled recovery job, and transition to `CANCELLED`/`FAILED` only after successful release. Gateway attachment now rechecks locked order/payment state so reconciliation cannot overwrite cleanup or webhook terminal outcomes. Scheduler, cleanup, reconciliation race protection, Razorpay 429/malformed response handling, circuit/timeout behavior, and existing Modulith publication recovery are covered by Testcontainers/WireMock integration tests. No Flyway migration was required because V3 already provides a 40-character payment status column. Manual-review financial resolution remains an operator runbook without an unsecured endpoint or automatic refunds; destructive infrastructure outage testing against development containers remains prohibited.
* **Batch F complete (F.1–F.8):** Audited HTTP, scheduling, executor, virtual-thread, Hikari, Redis, Razorpay, resilience and observability configuration. Added optional k6 catalog, authentication, cart, checkout/webhook and rate-limit workloads with smoke/normal/stress/spike/sustained profiles, a disposable MySQL/Redis/WireMock Compose environment, consistency checks and outage-recovery instructions. The local baseline passed smoke workloads and a 25-VU normal catalog run; no production optimization was justified, and performance workloads remain outside CI push verification. Maven verification passed 115 tests with architecture, Flyway and JaCoCo checks; the Batch F Docker build passed. Virtual-thread configuration is enabled, but the available runtime metrics cannot distinguish virtual from platform threads, so no permanent performance conclusion is claimed.
* **Batch F.1 complete:** Added synchronized Docker/Actuator/MySQL/Redis metrics capture, a 30-minute sustained profile, bounded JFR startup capture, virtual/platform configuration comparison, and low-stock checkout contention verification. Stress, spike, sustained, authentication, cart, checkout/webhook, and inventory-contention workloads passed with zero unexpected statuses. JFR recorded zero virtual-thread start/end/pinned events despite the configuration flag, so no runtime virtual-thread effectiveness is claimed. BCrypt-related CPU pressure was measured but not changed; no production optimization was justified. Results are documented in `performance/results/batch-f1-results.md`; advanced workloads remain outside CI.
* **Batch G.1 complete:** Operational Actuator endpoints require the deployment-only `ACTUATOR_TOKEN` header and ordinary customer JWTs are rejected; public health remains available. Checkout now persists immutable cart-item snapshots in V6 and paid-event cleanup consumes only unchanged snapshot rows, preserving post-checkout cart mutations and remaining idempotent. Incomplete Spring Modulith publications have bounded periodic resubmission with failure metrics. Targeted Actuator, checkout, paid-event and Flyway tests pass; final full-suite, image and scanner evidence is recorded in `docs/07-production-readiness.md`. Gitleaks and Trivy were executed in pinned disposable containers; CodeQL/ZAP/PIT remain explicitly unverified where local execution or a disposable running application was unavailable. Historical generated-log exposure remains a history-remediation decision and is not silently rewritten.
* **Batch G.2 complete:** Prometheus uses a runtime bearer-token file and a separate operator token protects the narrowly scoped audited gateway-order reconciliation workflow. V7 records reconciliation audit entries and V8 guards paid-order cart consumption with one durable row per order. Concurrent publication recovery and Actuator bearer authentication are covered; 124 tests pass with zero failures/errors, Flyway V1–V8 validates, and the batch-g2 Docker image builds. Direct path-specific virtual-thread diagnostics, CodeQL remote execution, ZAP, and PIT remain explicitly unverified or deferred.
* **Batch G.3 complete:** Customer authentication now has explicit email verification, short-lived issuer/audience JWTs, hashed rotating refresh sessions, distributed Redis revocation, password recovery endpoints, rate-limited auth endpoints, and an encrypted transactional email outbox. V9 is additive; historical customers remain unverified until an approved evidence-based migration process verifies them. Full verification passed 125 tests with zero failures/errors, Flyway V1–V9, and the batch-g3 Docker build. Dedicated forgot/reset, Redis outage, email-provider failure and multi-instance tests remain follow-up coverage gaps.
* **Batch G.3 review fixes:** Durable MySQL session revocation is the authority when Redis is unavailable or restarted; refresh rotation revokes the consumed access-token session; cookie state changes validate configured trusted origins; password writes respect BCrypt's 72-byte limit; email payload encryption uses a dedicated `EMAIL_ENCRYPTION_KEY`; and outbox workers claim rows with `SKIP LOCKED`, bounded exponential retry, and provider message keys. Docker-dependent Mailpit and multi-instance verification remains pending when disposable infrastructure is unavailable.
* **G.3.2 local acceptance:** 148 tests passed with zero failures, errors or skips, including architecture and Flyway V1–V10. JaCoCo line/branch coverage was 88.42%/65.29% overall and 90.26%/72.03% for authentication. Disposable Mailpit recovery, Redis restart and all 12 two-JVM scenarios passed, including interrupted outbox recovery. These results supersede the earlier pending checks. V10 requires coordinated cutover. Preserve strict refresh-family replay revocation, MySQL authority and the endpoint outage policy in `docs/06-resilience-and-recovery.md`. See `docs/07-production-readiness.md` for release limitations.
* All responses follow RFC 7807 `ProblemDetail` on errors.

### Isolated payment workloads

Use `python3 performance/scripts/purchases.py smoke --limits production` after Maven verification. See `performance/purchases.md` for escalation and fault commands. Keep the driver, packaged JAR, MySQL, Redis and WireMock inside the run's private network. Never substitute an existing database, gateway or .env. Count purchases using committed PAID orders with matching captures, webhook registrations, inventory and completed cart consumption. Stop escalating when host or pool saturation distorts results.

## 5. Permanent Git and CI workflow rules

### Commit management

After successful verification, automatically create reasonable, atomic commits for completed work. Every commit must follow Conventional Commits with a mandatory lowercase scope:

`<type>(<scope>): <description>`

Use concise, lowercase, imperative descriptions within 72 characters where practical. Use structured commit bodies for complex changes, explaining what changed, why it changed, and how it was verified. Never commit unrelated changes, credentials, or generated artifacts.

Preferred scopes include `auth`, `customer`, `catalog`, `cart`, `order`, `checkout`, `payment`, `razorpay`, `inventory`, `redis`, `scheduler`, `webhook`, `security`, `flyway`, `coverage`, `docker`, `maven`, `github-actions`, `config`, and `repo`.

Examples:

* `test(flyway): verify schema upgrade compatibility`
* `build(coverage): integrate jacoco reporting`
* `fix(payment): preserve reconciliation state`
* `ci(github-actions): resolve java 25 compatibility`
* `docs(testing): document coverage baseline`

### Push policy

The user initiates all Git pushes manually. Do not push automatically. After completing a batch, report commit IDs, verification results, and the number of commits ahead of `origin/main`, then stop and wait for the user to push.

### GitHub Actions monitoring

After the user pushes, use GitHub CLI to identify and monitor the workflow associated with the pushed commit SHA. Do not assume the newest run is the correct one. Use commands such as:

```bash
gh run list --branch main --limit 5
gh run watch <run-id> --exit-status
gh run view <run-id>
gh run view <run-id> --log-failed
gh run download <run-id>
```

### CI failure recovery

If remote CI fails, retrieve failure logs with GitHub CLI, identify the root cause, inspect the relevant source and configuration, and fix only confirmed defects with minimal changes. Run targeted tests and full verification, create properly scoped Conventional Commits, report the fix, and wait for the user to push again. Never blindly rerun failed workflows or suppress failing tests.

### Safety constraints

Request network permission when sandbox restrictions prevent GitHub CLI access. Never expose credentials or authentication tokens. Never force-push or rewrite history without explicit approval. Never modify persistent Docker volumes. Never proceed to the next batch until the current batch passes remote CI.
