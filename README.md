# Minimal E-Commerce Service

Production-oriented Spring Modulith modular monolith for an INR-paise e-commerce flow. It uses Java 21, Spring Boot 3.4, MySQL 8.4, Redis 7.4, Flyway, JWT/BCrypt authentication, and a Razorpay sandbox adapter.

## Architecture

```mermaid
flowchart LR
    Client[Customer / API Client] --> Security[JWT + rate limits]
    Security --> Customer[customer]
    Security --> Catalog[catalog]
    Security --> Cart[cart]
    Security --> Order[order]
    Order --> CartAPI[cart api]
    Order --> CatalogAPI[catalog api]
    Order --> Razorpay[integration.razorpay]
    Razorpay --> Gateway[Razorpay Sandbox]
    Order --> MySQL[(MySQL 8.4)]
    Catalog --> MySQL
    Cart --> MySQL
    Catalog --> Redis[(Redis 7.4)]
    Order -. OrderPaidEvent / outbox .-> Cart
    MySQL -. Flyway + event_publication .-> Order
```

The modules communicate through named public `api` interfaces or the `OrderPaidEvent`; internal classes are not cross-imported. Product catalog, order history, stock, and carts are persisted in MySQL. Redis is used for product caching and rate limiting.

## Enforced business invariants

1. Order totals are calculated from live MySQL product prices, never client-supplied amounts.
2. Razorpay webhook amounts must exactly match the persisted payment amount.
3. Stock reservation is an atomic conditional SQL update, so stock never becomes negative.
4. Order status changes are guarded domain transitions without a public status setter.
5. Razorpay signatures use the exact raw request bytes and constant-time HMAC comparison.
6. Checkout checks `(customer_id, idempotency_key)` before stock reservation or gateway calls.
7. Webhooks verify the raw body, register durable `(provider, event_id)` records, lock `Order -> Payment -> Product inventory`, and publish `OrderPaidEvent` in the transaction outbox only for successful non-cancelled orders. Late captures are persisted for reconciliation without automatic refunds.

## Local Docker quickstart

Requirements: Docker, Docker Compose v2, and Java 21 for running the application locally. CI runs the same Maven build on JDK 25 while the Maven and Docker release target remains Java 21.

```bash
cp .env.example .env
# Edit .env with Razorpay sandbox values and a random JWT_SECRET.
docker compose --env-file .env -f deploy/docker/docker-compose.yml up --build
```

The API is available at `http://localhost:8080`; MySQL is on `localhost:3306` and Redis on `localhost:6379`. Add observability services with:

```bash
docker compose --env-file .env -f deploy/docker/docker-compose.yml --profile observability up --build
```

Run the complete verification gate:

```bash
./mvnw -B -ntp verify
```

Tests use the locally cached `mysql:8.4` and `redis:7.4-alpine` images through singleton Testcontainers.

Flyway compatibility is exercised by `FlywayMigrationIT` against MySQL 8.4. It migrates empty, V1, and V2 schemas through V6 plus the repeatable seed migration, validates checksums, preserves representative historical records, and verifies the V3/V4/V5/V6 constraints and indexes. The applied migrations are not modified by these tests.

Rate limiting uses Redis-backed Bucket4j buckets. Product requests are keyed by client IP and checkout requests by the authenticated identity; production defaults are 100 and 5 requests per one-minute refill period respectively. Redis connectivity is required at startup, so an unavailable Redis instance fails application startup rather than silently bypassing the limit. The test suite overrides only the refill period and capacities in its dedicated rate-limit context.

Scheduled stale-order cleanup and gateway reconciliation are disabled by the normal `test` profile to keep fixture cleanup isolated. `ScheduledBackgroundProcessingIT` enables the real Spring scheduler with short test-only intervals, verifies execution against MySQL/Redis Testcontainers, and explicitly stops those scheduler tasks after the class. Production defaults remain five-minute stale cleanup and one-minute gateway reconciliation. Expired inconclusive gateway lookups remain manual-review cases and do not release reserved inventory.

Resilience and manual-review procedures are documented in [`docs/06-resilience-and-recovery.md`](docs/06-resilience-and-recovery.md). Confirmed checkout compensation failures enter durable recovery and are retried transactionally; ambiguous gateway creation remains receipt-based reconciliation, and late captures do not trigger automatic refunds.

## Continuous integration

`.github/workflows/ci.yml` runs on pushes and pull requests targeting `main`, or manually through `workflow_dispatch`. It uses a GitHub-hosted Ubuntu 24.04 runner, Temurin JDK 25, Maven dependency caching, Docker for MySQL/Redis Testcontainers, and the single command `./mvnw -B -ntp verify`. Surefire includes unit, integration, architecture, WireMock, and Testcontainers tests; Failsafe is not configured. The job then builds the existing `deploy/docker/Dockerfile` locally without publishing the image.

Test reports are uploaded as the `test-reports-<run-id>` artifact for seven days, including when verification fails. JaCoCo HTML/XML reports are uploaded separately as `coverage-report-<run-id>`; locally they are available at `target/site/jacoco/index.html` and `target/site/jacoco/jacoco.xml`. Coverage is measured across the single Maven test execution and currently has no enforcement threshold. The workflow uploads only test/coverage reports and dumps; it does not upload environment files, credentials, database dumps, or application configuration.

For a local CI-equivalent run, ensure Docker is available, use the test profile’s dummy credentials, and run:

```bash
chmod +x mvnw
./mvnw -B -ntp verify
docker version
docker build --file deploy/docker/Dockerfile --tag minimal-ecommerce-service:ci .
```

If CI fails, inspect the failed step first, download the `test-reports-<run-id>` artifact, and compare Docker/Testcontainers availability, Flyway output, and the Surefire XML/text reports. Do not add production credentials to the workflow; integration tests use Testcontainers and WireMock with test-only configuration.

## Performance testing

Optional k6 workloads and a disposable MySQL/Redis/WireMock environment are in [`performance/`](performance/). They are deliberately excluded from Maven and CI push verification. Run with test-only runtime tokens, for example `PERF_ACTUATOR_TOKEN=local-performance-actuator-token PERF_OPERATOR_TOKEN=local-performance-operator-token docker compose -p ecommerce-performance -f performance/docker-compose.yml up --build -d`, prepare the disposable product with `./performance/scripts/prepare-data.sh`, then select `smoke`, `normal`, `stress`, `spike`, or `sustained` with `K6_PROFILE`. Never point the workloads at a development or production service. The Batch F baseline and the advanced Batch F.1 metrics, capacity and JFR results are recorded in [`performance/results/batch-f-baseline.md`](performance/results/batch-f-baseline.md) and [`performance/results/batch-f1-results.md`](performance/results/batch-f1-results.md).

The Batch G production-readiness assessment is documented in [`docs/07-production-readiness.md`](docs/07-production-readiness.md). Only `/actuator/health` is public; metrics require the deployment-only `ACTUATOR_TOKEN` via `Authorization: Bearer` or `X-Operational-Token`, never an ordinary customer JWT. Compose Prometheus reads the token from the runtime-only file configured by `ACTUATOR_TOKEN_FILE`; create that file during deployment and never commit it. The internal reconciliation endpoint separately requires `OPERATOR_TOKEN` and an audited deployment identity boundary.

Customer authentication uses `/api/v1/auth/register`, `/login`, `/verify-email`, `/verification/resend`, `/refresh`, `/logout`, `/logout-all`, `/forgot-password`, and `/reset-password`. Registration and password recovery return generic responses and require email-provider delivery; duplicate registration responses do not disclose whether an email exists. Verification and reset tokens are single-use, expiring, and stored as hashes. Access tokens last 15 minutes by default. Refresh tokens are rotated and delivered in Secure, HttpOnly, SameSite cookies; local test profiles disable the Secure flag for MockMvc. Existing customer rows are unverified by V9 and must be verified through an approved operational process rather than silently migrated.

Authentication review controls: refresh rotation serializes on the refresh-session row. Exactly one legitimate simultaneous use succeeds; a second use of the consumed token is treated as replay and revokes the session family. Revoked access sessions are checked against durable MySQL state when Redis is unavailable or has lost its keys, so a Redis restart cannot restore access. Cookie-backed refresh/logout requests with an `Origin` header must match `app.authentication.trusted-origins`; requests without an Origin remain compatible with non-browser clients. Password write inputs are limited to 72 UTF-8 bytes, matching BCrypt's effective limit.

Email payloads use AES-GCM with a dedicated `EMAIL_ENCRYPTION_KEY`, never `JWT_SECRET`. Delivery uses row locking (`SKIP LOCKED`) for multi-instance workers, exponential backoff, and eight attempts; `message_key` is carried to the provider as an idempotency hint. Configure `EMAIL_PROVIDER=smtp` with the optional `mailpit` Compose profile for disposable local delivery (`docker compose --profile mailpit up`). Provider-side idempotency remains required to eliminate duplicates after an ambiguous provider timeout.

Expected HTTP 429 responses and documented business rejections are separated from unexpected failures using the k6 `unexpected_status` metric. After checkout workloads, inspect disposable MySQL for negative stock, duplicate idempotency keys, and order/payment inconsistencies. Raw k6 summaries stay outside Git.

For local coverage diagnosis, open the JaCoCo HTML report and review the module/package counters before adding tests. Prefer focused tests for uncovered financial transitions, compensation, reconciliation, inventory, rollback, authentication, idempotency, error handling, or background-processing branches. Do not add exclusions or tests whose only purpose is increasing a percentage.

Recommended GitHub branch protection for `main`: require pull requests, require the `Verify and build image` status check, require branches to be up to date, require at least one review, and disable force pushes and branch deletion. These settings must be applied in GitHub because they cannot be verified from this empty remote.

## API summary

| Method | Endpoint | Auth | Purpose |
|---|---|---|---|
| POST | `/api/v1/auth/register` | Public | Register and receive a verification-required response |
| POST | `/api/v1/auth/login` | Public | Authenticate and receive JWT |
| GET | `/api/v1/products?cursor=&limit=` | Public | Active products with cursor pagination |
| GET | `/api/v1/products/{id}` | Public | Active product details |
| GET | `/api/v1/cart` | JWT | Read current cart |
| POST | `/api/v1/cart/items` | JWT | Add/increase a cart item |
| DELETE | `/api/v1/cart/items/{productId}` | JWT | Remove a cart item |
| POST | `/api/v1/checkout` | JWT + `Idempotency-Key` | Reserve stock and create payment order |
| GET | `/api/v1/orders?cursor=&limit=` | JWT | Cursor-paginated order history |
| POST | `/api/v1/webhooks/razorpay` | HMAC headers | Capture verified Razorpay events |
| GET | `/actuator/health` | Public | Health status |
| GET | `/actuator/prometheus` | Operational token | Prometheus metrics |

Errors use RFC 7807 `ProblemDetail`. Validation, malformed JSON, missing headers, unsupported methods, and unsupported content types have stable error codes and sanitized details; trace IDs are included when available. Stock conflicts return HTTP 409 with code `INSUFFICIENT_STOCK`; rate-limit breaches return HTTP 429 with `RATE_LIMIT_EXCEEDED` and `Retry-After`; confirmed upstream Razorpay rejections return HTTP 502 after compensation. Razorpay checkout uses a centralized 10-second operation timeout and an 11-second bounded checkout deadline; ambiguous outcomes are persisted for reconciliation and are not retried.

## Production notes

Secrets are supplied through environment variables and are never committed. Product creation, price edits, stock refills, shipping transitions, and other administrative operations are intentionally performed through controlled SQL rather than an admin UI. Webhook delivery should target `/api/v1/webhooks/razorpay` through a secure public tunnel only in sandbox testing.
