# F.2 payment workloads

Run from the checkout root on Linux with Docker Engine, a static Linux k6 executable on PATH, Python 3.10+ with bcrypt, Java 21 and the Maven wrapper. Cache mysql:8.4, redis:7.4-alpine, wiremock/wiremock:3.9.1 and eclipse-temurin:21-jdk first. Run `./mvnw -B -ntp verify` after Java changes to produce a current, single executable JAR under target. Maven runs the architecture, Flyway, payment and scheduler regression tests. The workload itself requires no sandbox account, public URL, manual approval or .env.

```bash
python3 performance/scripts/purchases.py smoke --limits production
```

Each invocation creates a fresh internal Docker network with no published ports. It runs the packaged JAR with the prod profile, disposable MySQL and Redis on tmpfs, local WireMock and an isolated k6 driver. Docker uses cached images only. The driver resolves the app exclusively by its private alias. The app uses the mock's private address and the logging email provider. The runner generates independent secrets in memory, passes values through environment variables or stdin and suppresses container logs. Run only on a trusted Docker host. Docker administrators can inspect ephemeral environments. The script never accepts a target URL, database address, preexisting container or Compose project. It removes containers by returned ID and removes only its own network on exit. A hard kill can strand resources. Inspect the unique payment-run label and network membership before any manual cleanup. Never run a global cleanup.

The driver waits for health and Flyway V1–V10. Before load it generates one random password and one salted BCrypt 2a hash at cost 10 per run. All verified fixture buyers share that hash. Their IDs and emails are distinct. Each iteration uses a different buyer, logs in through the real API and uses that login's bearer JWT. The simultaneous same-key requests deliberately share one login. The script never refreshes a JWT. Even a long soak uses fresh logins for short purchases, so it cannot test session renewal. An expired JWT during a purchase fails the request.

Each purchase reads a 1,000-paise product, adds one unit, checks out and polls the authenticated cart after capture for up to 20 seconds. WireMock implements the subset of the order-create contract used here. It echoes the receipt, amount and currency and derives a synthetic order ID from the receipt. The Java adapter reads the ID and supplies the amount and INR locally. k6 generates the payment and event IDs, builds the captured-payment envelope, computes HMAC-SHA256 on the exact JSON bytes, and posts them to the actual webhook endpoint. The controller passes raw bytes to PaymentService, which verifies the signature through RazorpayAdapter before parsing or changing state. No live provider authorization, provider-side validation, or complete Razorpay schema compatibility is implied.

The k6 elapsed time used for paid/s **includes login**, BCrypt verification, catalog and cart operations, checkout, webhook handling, polling and any pacing. Login metrics are separate observations within this same interval. Fixture creation, hash generation, startup, migrations, pre-load outage probes, final SQL and teardown are excluded. For the restart probe, k6 ends after webhook acceptance. The host checks recovery separately and omits paid/s.

## Scenario commands

Use the following shell function or substitute the full Python command. Run one at a time. Inspect CPU, free memory, Hikari and failed checks between stages. The initial default sizes are targets only. Scale down with --count and --vus before using the larger presets. The runner requires at least 2,600 MiB plus 8 MiB per VU available on the host and stops below 650 MiB. It does not attempt to detect every form of host contention.

```bash
payment_run() { python3 performance/scripts/purchases.py "$@"; }
payment_run smoke --limits production             # 10 buyers
payment_run smoke --count 30 --vus 4 --limits production
payment_run baseline                              # 1,000 buyers
payment_run stress --count 1500 --vus 12          # measured step
payment_run spike --count 16 --vus 16             # short burst
# Larger hosts only, after intermediate stages
payment_run stress                                # 10,000, 32 VUs
payment_run spike                                 # 500, 500 VUs
payment_run soak --seconds 75 --vus 2             # bounded check
payment_run soak --seconds 3600 --vus 2           # use 7200 for two hours
payment_run inventory --count 20 --vus 8 --stock 3
payment_run idempotency                           # simultaneous checkout pairs
payment_run duplicate                             # same event ID twice
payment_run concurrent                            # distinct IDs, same payment
payment_run storm                                 # 12 deliveries per ID
payment_run mixed                                 # additional list, cart and history reads
payment_run reject                                # gateway 400, compensation
payment_run timeout                               # 13 s gateway delay, ambiguous creation
payment_run delayed --delay 2                     # seconds before valid capture
payment_run invalid                               # invalid signature, then valid
payment_run amount                                # signed wrong amount, then valid
payment_run redis
payment_run mysql
payment_run restart
```

Capacity mode raises only the disposable app's auth, catalog and checkout quotas to 100,000/minute. Production mode keeps the current 20/100/5 defaults. One driver IP shares the auth and catalog buckets. A 429 in production mode counts separately from business rejections. Capacity mode fails on throttling. The inventory workload requires the configured number of winners. For other scenarios --products defaults to eight and --stock defaults to the fixture count per product. Each VU runs sequential iterations unless the scenario explicitly batches requests. Spike configures concurrency without a synchronized checkout barrier. Soak uses constant VUs with at most one new buyer per VU per second. Omit --count for soak. For fixed counts --seconds sets the k6 execution deadline. The runner also bounds startup, HTTP calls, recovery and backlog drain.

Redis interruption pauses the disposable server and requires HTTP 503 on login. MySQL interruption pauses its container and requires the health probe to fail or time out. Both resume before a complete purchase. Restart holds the cart-consumption guard table in a separate MySQL connection, confirms an incomplete publication after capture, kills only the app, releases the lock and starts the same app before verifying durable recovery. It intentionally omits client-side cart timing across the crash.

Run the existing domain tests for stale cancellation, late capture, concurrent cleanup, incorrect currency in reconciliation evidence, and rollback. These tests exercise the lock and recovery boundaries without changing production clocks or editing financial records.

```bash
./mvnw -B -ntp -Dtest=StaleOrderCleanupIT,PaymentWebhookIT,PaymentCleanupConcurrencyIT,CheckoutIT,OrderPaidEventIT test
```

The rate overrides are passed by name only to the newly created app container. Neither the parent environment, application files, development Compose project nor any existing container is updated. The disposable Redis instance holds its own buckets.

## Reading results

A successful invocation ends with PASS and exits zero. The k6 JSON includes successful logins, physical checkout attempts, completed cart polls, expected faults, expected stock rejections, throttles and unexpected errors. Timings in milliseconds are p50/p95/p99. Purchase time starts before authentication. Cart delay starts after the webhook response batch, so polling adds measurement error. Paid/s uses committed PAID rows divided by the load interval. The completion ratio uses logical checkouts, counting each same-key pair once. Setup, migrations and teardown are outside this interval. Very short runs include cold code paths. Reject and timeout intentionally record zero paid purchases.

Final SQL runs in a read-only transaction. It reconstructs expected fixture product IDs and compares stock with initial units minus paid and pending reservations. It checks distinct buyer sessions, selected product, snapshot fields, payment states, expected event IDs per payment, exactly one completed publication and consumption guard per paid order, empty paid carts and retained unpaid snapshots. The driver checks WireMock creates, expected winners, completions and a bounded drain to zero incomplete publications. Final-state checks cannot detect offsetting transient mutations or prove a listener was invoked only once.

Lock waits and deadlocks are cumulative for the fresh database. Sample peaks report aggregate container CPU (100% per logical processor), memory, active/max Hikari connections, Redis cumulative mean command service time in microseconds, Redis local ping mean in milliseconds and event backlog. The sampler can miss brief peaks, especially in cold runs shorter than its interval. See [recorded runs](results/batch-f2.md).
