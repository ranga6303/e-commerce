# Batch F performance baseline

Recorded locally on 2026-12-13 using the disposable stack in
`performance/docker-compose.yml`. The host had 12 CPUs, 7.6 GiB RAM, 2 GiB
swap, Docker Engine 29.7.2, k6, and Java 21.0.13. MySQL and Redis had no
named or external volumes. Razorpay traffic was handled only by local
WireMock.

## Workloads

| Scenario | Profile | VUs | Requests | Throughput | p95 | Unexpected statuses |
|---|---:|---:|---:|---:|---:|---:|
| Catalog | smoke | 2 | 130 | 3.20 req/s | 10.7 ms | 0% |
| Catalog | normal | 25 max | 14,982 | 124.75 req/s | 6.54 ms | 0% |
| Authentication | smoke | 2 | 119 | 2.88 req/s | 76.36 ms | 0% |
| Cart lifecycle | smoke | 2 | 286 | 7.13 req/s | 69.06 ms | 0% |
| Checkout, idempotency and webhook | smoke | 2 | 292 | 6.95 req/s | 64.90 ms | 0% |
| Rate limit | smoke | 2 | 61,311 | 1,532.74 req/s | 1.86 ms | 0% |

The rate-limit run intentionally used a five-request test capacity. Its raw
k6 transport-failure counter was high because expected HTTP 429 responses are
classified as failed by k6; the workload's `unexpected_status` metric accepted
only the documented 200/429 outcomes and passed. Authentication similarly
accepted expected invalid-login responses separately from unexpected failures.

Checkout used one disposable customer per VU, unique gateway receipts from
the request body, repeated idempotency keys, and signed `payment.captured`
webhooks. After the run, the database reported zero negative-stock rows, zero
duplicate customer/idempotency-key groups, and zero order/payment state
inconsistencies.

## Runtime audit

`spring.threads.virtual.enabled=true` is present in
`src/main/resources/application.yml`. No `@Async`, custom executor, custom
task scheduler, or Spring `TaskExecutor` bean was found. The Razorpay adapter
uses the common `CompletableFuture` executor. Scheduling is configured by
`src/main/java/com/ramaking/demo/order/internal/config/SchedulingConfiguration.java`
and is disabled in the ordinary test profile. Hikari is configured with a
10-connection maximum and five idle connections in `application.yml`.

The disposable app reported 39 live JVM threads, 346 MB used heap, zero active
and zero pending Hikari connections at the post-run sample, and 61 OS threads
in `/proc/1/task`. The image does not contain `jcmd` or `jstack`, and the
exposed Actuator metrics do not label virtual versus platform threads, so this
run confirms the configuration flag but does not claim a definitive runtime
virtual-thread attribution. No platform-versus-virtual throughput comparison
was made; enabling virtual threads permanently is therefore not justified by
this baseline.

## Failure recovery probes

Stopping disposable Redis produced an application error for a cache-backed
request; restarting Redis restored HTTP 200. Stopping disposable MySQL caused
the request to time out; restarting MySQL restored HTTP 200 after Hikari
reconnected. These probes did not touch development containers or volumes.

## Interpretation and limits

No evidence-based production optimization was applied. The stable measured
maximum in this pass was the 25-VU normal catalog profile. Stress, spike and
sustained profiles are defined and runnable but were not used as CI workloads
or treated as capacity certification. CPU utilization was not retained as a
meaningful post-run sample because the Actuator value was sampled after load;
repeatable host-level CPU and GC sampling remains a follow-up measurement.

