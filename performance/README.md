# Performance testing

This directory contains optional local k6 workloads. They are not part of the Maven or GitHub Actions verification path.

## Safety and environment

The supplied Docker Compose stack is disposable: MySQL and Redis use container writable layers only, with no named or external volumes. Razorpay is replaced by a local WireMock container. Never point `BASE_URL` or `RAZORPAY_API_URL` at a development, staging, or production service.

Requirements: Docker Compose v2, k6, and approximately 4 CPU cores and 4 GiB of free memory. The host used for the recorded baseline had 12 CPUs, 7.6 GiB RAM, 2 GiB swap, Java 21.0.13, and Docker Engine 29.7.2.

Start the isolated environment:

```bash
docker compose -p ecommerce-performance -f performance/docker-compose.yml up --build -d
./performance/scripts/prepare-data.sh
```

Run a workload with one of the documented profiles:

```bash
K6_PROFILE=smoke BASE_URL=http://127.0.0.1:18080 \
  k6 run performance/scenarios/catalog.js
```

Available profiles are `smoke`, `normal`, `stress`, `spike`, and `sustained`. Profiles define stages and thresholds in `performance/profiles.js`; virtual users are not requests per second because request duration and the script’s pacing affect throughput.

Run the scenarios independently:

```bash
k6 run performance/scenarios/catalog.js
k6 run performance/scenarios/authentication.js
k6 run performance/scenarios/cart.js
k6 run performance/scenarios/checkout.js
k6 run performance/scenarios/rate-limit.js
```

The scenarios accept `BASE_URL`, `PRODUCT_ID`, `PERF_PASSWORD`, `K6_PROFILE`, and `K6_SLEEP_SECONDS`. They create disposable customers through the public registration API. Expected business responses are explicitly accepted and counted separately from unexpected failures: checkout accepts successful responses, conflicts, upstream failures, and 429 responses; rate-limit accepts 2xx and 429 responses; other unexpected 5xx responses fail the threshold.

After checkout or contention workloads, verify consistency from the isolated MySQL container, for example by checking that product stock is never negative and that the count of orders per `(customer_id, idempotency_key)` is one. The workload does not make financial assertions from HTTP status alone.

Stop and remove only the disposable performance containers (there are no performance volumes):

```bash
docker compose -p ecommerce-performance -f performance/docker-compose.yml down
```

Each run should save the k6 JSON summary outside Git, for example `k6 run --summary-export=/tmp/catalog-smoke.json ...`. Record throughput, p50, p95, p99, error rate, profile, duration, host resources, database pool saturation, and Redis/MySQL metrics in `performance/results/`. Do not commit raw credentials, response bodies, or generated reports.

The first Batch F run establishes a baseline; no performance optimization is considered justified until the same profile is repeated under identical resource limits and compared before/after.
