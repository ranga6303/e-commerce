# Minimal E-Commerce Service

Production-oriented Spring Modulith modular monolith for an INR-paise e-commerce flow. It uses Java 21, Spring Boot 3.5, MySQL 8.4, Redis 7.4, Flyway, JWT/BCrypt authentication, and a Razorpay sandbox adapter.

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

Rate limiting uses Redis-backed Bucket4j buckets. Catalog and authentication requests use separate IP buckets (100 and 20 per minute by default). Checkout allows five requests per authenticated identity per minute. Redis is required at startup. See the [runtime outage policy](docs/06-resilience-and-recovery.md#infrastructure-failures) for 429 versus 503 handling.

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

For end-to-end purchases, follow the [F.2 isolated payment workload](performance/purchases.md). It runs the packaged application, authenticates fixture customers, sends signed webhook events, and verifies paid orders, stock and cart consumption in MySQL.

Optional k6 workloads and a disposable MySQL/Redis/WireMock environment are in [`performance/`](performance/). They are deliberately excluded from Maven and CI push verification. Run with test-only runtime tokens, for example `PERF_ACTUATOR_TOKEN=local-performance-actuator-token PERF_OPERATOR_TOKEN=local-performance-operator-token docker compose -p ecommerce-performance -f performance/docker-compose.yml up --build -d`, prepare the disposable product with `./performance/scripts/prepare-data.sh`, then select `smoke`, `normal`, `stress`, `spike`, or `sustained` with `K6_PROFILE`. Never point the workloads at a development or production service. The Batch F baseline and the advanced Batch F.1 metrics, capacity and JFR results are recorded in [`performance/results/batch-f-baseline.md`](performance/results/batch-f-baseline.md) and [`performance/results/batch-f1-results.md`](performance/results/batch-f1-results.md).

The Batch G production-readiness assessment is documented in [`docs/07-production-readiness.md`](docs/07-production-readiness.md). Only `/actuator/health` is public; metrics require the deployment-only `ACTUATOR_TOKEN` via `Authorization: Bearer` or `X-Operational-Token`, never an ordinary customer JWT. Compose Prometheus reads the token from the runtime-only file configured by `ACTUATOR_TOKEN_FILE`; create that file during deployment and never commit it. The internal reconciliation endpoint separately requires `OPERATOR_TOKEN` and an audited deployment identity boundary.

See the [authentication endpoints](docs/05-api-contracts-and-errors.md#2-rest-endpoints-apiv1). Registration returns 201 for both new and duplicate addresses, but the customer ID differs. Password recovery returns a generic response. Verification and reset tokens expire and are single-use. Access tokens last 15 minutes by default. Refresh cookies default to Secure, HttpOnly and SameSite=Strict. V9 leaves historical accounts unverified pending an approved verification process.

Serialize refreshes across tabs. Reusing a consumed refresh token revokes that login's entire family, including a simultaneous winner's replacement credentials. Other device logins remain independent. MySQL preserves revocation across Redis loss. Cookie-backed refresh/logout requests with an `Origin` header must match `app.authentication.trusted-origins`. Password writes are limited to 72 UTF-8 bytes.

**Upgrade warning.** Drain all V9 writers before applying V10. Follow the [coordinated upgrade procedure](docs/07-production-readiness.md#v10-coordinated-authentication-deployment). SMTP retries can produce duplicates. Encrypted message bodies persist after delivery and require an operator retention policy.

G.3.2 passed 148 tests and 12 separate two-JVM scenarios locally. See [production readiness](docs/07-production-readiness.md) for coverage, shutdown and security scan evidence.

### Verification and password reset email

Keep `EMAIL_ENCRYPTION_KEY` stable across rebuilds. The outbox uses this separate AES-GCM key to decrypt pending messages. The default `logging` provider completes work locally without sending mail. Do not switch to logging to troubleshoot pending SMTP messages.

| Setting | Disposable Mailpit in Compose | Resend SMTP |
|---|---|---|
| EMAIL_PROVIDER | smtp | smtp |
| EMAIL_HOST | mailpit | smtp.resend.com |
| EMAIL_PORT | 1025 | 587 |
| EMAIL_USERNAME | empty | resend |
| EMAIL_PASSWORD | empty | Existing API key from the runtime secret store |
| EMAIL_SMTP_AUTH | false | true |
| EMAIL_STARTTLS | false | true |
| EMAIL_FROM_ADDRESS | Local test address | Address on a verified sender domain |

Set `EMAIL_FROM_NAME` for the sender display name. Start the optional `mailpit` Compose profile only for local capture. When running the JVM on the host, use the published Mailpit host and port. Never use real credentials in disposable tests.

The local Compose API listens on loopback. Keep `PUBLIC_APP_URL=http://localhost:8080`, `EMAIL_VERIFICATION_PATH=/verify-email` and `EMAIL_PASSWORD_RESET_PATH=/reset-password` for manual API testing. These links target the device opening the email and there is no frontend route. On the same machine, submit the token privately in the JSON body of `POST /api/v1/auth/verify-email`. Avoid putting the token in logs, shell history or shared screenshots.

After checking for pending work, apply changes with `docker compose --env-file .env -f deploy/docker/docker-compose.yml up -d --build --no-deps app`. See [outbox recovery](docs/06-resilience-and-recovery.md#authentication-and-email-recovery).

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
