# Batch F.1 performance results

These measurements were collected locally on the same disposable host used for
the Batch F baseline: 12 CPUs, 7.6 GiB RAM, 2 GiB swap, Docker Engine 29.7.2,
Java 21.0.13, MySQL 8.4, Redis 7.4, k6, and local WireMock. No persistent
development volumes or real Razorpay endpoints were used.

## Workload results

| Workload | Profile | Requests | Throughput | p95 | p99 | Unexpected statuses |
|---|---:|---:|---:|---:|---:|---:|
| Catalog stress | stress, 100 VUs | 97,272 | 539.81 req/s | 6.19 ms | 10.25 ms | 0% |
| Catalog spike | spike, 100 VUs | 39,266 | 603.30 req/s | 6.15 ms | 10.82 ms | 0% |
| Catalog sustained | 25 VUs for 30 minutes | 449,704 | 234.20 req/s | 5.93 ms | 9.10 ms | 0% |
| Authentication | normal, 25 VUs | 8,365 | 68.98 req/s | 116.61 ms | 140.16 ms | 0% |
| Cart lifecycle | normal, 25 VUs | 19,025 | 158.28 req/s | 125.48 ms | 162.37 ms | 0% |
| Checkout and signed webhooks | normal, 25 VUs | 12,640 | 104.88 req/s | 80.63 ms | 87.17 ms | 0% |
| Low-stock checkout contention | stress, 100 VUs | 37,929 | 210.63 req/s | 494.75 ms | 624.22 ms | 0% |

Expected invalid-login, inventory-conflict, and rate-limit responses were
excluded from `unexpected_status`; they were not treated as application
failures. The sustained run completed its 30-minute steady-state window and
its ramp-down without a threshold breach.

## Runtime metrics

The 30-minute catalog capture produced 600 five-second samples. Maximum
observed values were app CPU 51.28%, app memory 10.16% of the Docker limit,
MySQL CPU 13.08%, Redis CPU 10.72%, Hikari active connections 2, and Hikari
pending connections 0. JVM used heap peaked at approximately 418 MB.

Authentication was the first observed resource pressure point: the app peaked
at approximately 1,006% Docker CPU during the 25-VU normal run while Hikari
pending remained zero. This is consistent with BCrypt password verification,
not a database-pool bottleneck. No optimization was applied because changing
password work factors would require a security decision and broader benchmark
validation.

## Virtual-thread comparison

The same normal catalog profile, data, resource limits, and WireMock setup was
run twice:

| Configuration | Throughput | p95 | p99 | App CPU max | App memory max | Hikari pending max |
|---|---:|---:|---:|---:|---:|---:|
| `SPRING_THREADS_VIRTUAL_ENABLED=true` | 125.73 req/s | 5.74 ms | 8.41 ms | 35.80% | 10.80% | 0 |
| `SPRING_THREADS_VIRTUAL_ENABLED=false` | 124.96 req/s | 6.43 ms | 9.19 ms | 91.12% | 9.44% | 0 |

The virtual-enabled run was modestly better in this sample, but the JFR
recording reported zero `jdk.VirtualThreadStart`, `jdk.VirtualThreadEnd`, and
`jdk.VirtualThreadPinned` events. The application has no custom executor,
`@Async` listener, or scheduler executor to benchmark separately. Therefore
the comparison is a configuration comparison, not proof of actual virtual
thread request/listener/scheduler execution. No permanent production change
was made.

## Correctness and recovery

After normal checkout, webhook, and low-stock contention runs:

- negative inventory rows: 0;
- duplicate `(customer_id, idempotency_key)` groups: 0;
- contradictory order/payment states: 0;
- duplicate processed webhook event groups: 0;
- final low-stock product quantity: 0, never negative;
- disposable Redis and MySQL interruption recovery: passed in the Batch F probes.

## Capacity interpretation

The maximum stable local workload observed was 100 VUs for catalog spike/stress
and 25 VUs for the 30-minute sustained profile. These are local benchmark
observations, not production capacity claims. Remaining limitations are peak
GC allocation analysis by business workload, direct `Thread.currentThread().isVirtual()`
instrumentation for every execution path, and repeated runs sufficient for
statistical confidence.
