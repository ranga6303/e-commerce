# Performance testing

Use the [F.2 automated payment harness](purchases.md) for verified-customer checkout, signed capture, cart consumption, contention, and fault recovery. It starts its own isolated stack. The older Compose and k6 workloads below predate mandatory email verification and their request rates do not measure paid purchases.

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

The `sustained` profile runs for 30 minutes at 25 VUs. Before advanced runs, define stopping conditions: stop if `unexpected_status` crosses its profile threshold, p95/p99 crosses its latency threshold, Docker memory exceeds 85% for five samples, CPU remains above 90% for five samples, Hikari pending connections remain non-zero, or MySQL lock waits grow continuously. These are safety boundaries for this host, not production capacity targets.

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

Capture synchronized runtime evidence during a run with:

```bash
./performance/scripts/capture-metrics.sh /tmp/performance-metrics 5 120
```

This records Docker CPU/memory/network/PID samples, Actuator JVM/HTTP/Hikari metrics, Redis INFO statistics, MySQL statement digests, lock counts, and whether JFR tooling was available. The current JRE image does not include `jcmd` or `jstack`, so the collector records that limitation instead of claiming a JFR capture. Run `./performance/scripts/verify-consistency.sh` after checkout or contention tests.

For the virtual-thread comparison, recreate only the disposable app with `PERF_VIRTUAL_THREADS=true` and `PERF_VIRTUAL_THREADS=false`, run the same profile and data preparation, and compare the k6 summary plus captured metrics. The application does not currently expose a thread-origin metric; use a JDK diagnostic image or JFR-enabled runtime for definitive `Thread.currentThread().isVirtual()` evidence. Custom executors and scheduled jobs must be assessed separately because Spring Boot’s virtual-thread switch does not convert arbitrary executors.

The disposable runtime includes `jfr` but not `jcmd`. To capture a bounded recording without attaching to production or development JVMs, recreate the app with `PERF_JAVA_TOOL_OPTIONS='-XX:StartFlightRecording=filename=/tmp/batch-f1.jfr,duration=150s,settings=profile'`, run a workload, and copy the recording with `docker cp`. The option is intentionally empty by default.

Stop and remove only the disposable performance containers (there are no performance volumes):

```bash
docker compose -p ecommerce-performance -f performance/docker-compose.yml down
```

Each run should save the k6 JSON summary outside Git, for example `k6 run --summary-export=/tmp/catalog-smoke.json ...`. Record throughput, p50, p95, p99, error rate, profile, duration, host resources, database pool saturation, and Redis/MySQL metrics in `performance/results/`. Do not commit raw credentials, response bodies, or generated reports.

The first Batch F run establishes a baseline; no performance optimization is considered justified until the same profile is repeated under identical resource limits and compared before/after.
