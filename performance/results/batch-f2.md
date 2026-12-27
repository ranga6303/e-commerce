# F.2 local payment evidence

Run on 2026-12-27 using the [scenario commands and parameters](../purchases.md). The host reported 12 logical CPUs, 7.6 GiB RAM, 2 GiB swap and roughly 4.7–5 GiB available at stage entry. Docker Engine 29.7.2 ran Temurin 21.0.13, MySQL 8.4, Redis 7.4 and WireMock 3.9.1 alongside k6 2.3.0. The app heap cap was 768 MiB. These are closed-loop local runs with login on every purchase. There is no remote gateway latency or external traffic.

## Verification

`./mvnw -B -ntp verify` completed in 4 min with 151 tests and zero failures, errors or skips. Architecture and Flyway passed. Every packaged run checked MySQL for successful V1–V10 installation. StaleOrderCleanupIT, PaymentWebhookIT and PaymentCleanupConcurrencyIT cover expired cancellation, late capture into CAPTURED_REQUIRES_RECONCILIATION and capture versus cleanup under the real locks. CheckoutIT covers mismatched currency during reconciliation. These are integration tests, separate from the packaged workloads. The HTTP mismatch probe used amount. No claim is made about rejecting a currency-only webhook mismatch.

## Closure reconciliation

**Accepted for the executed workloads only.** The 16-VU burst and 75-second paced soak are limited checks. The 500-VU spike, 60–120 minute soak and 10,000-attempt stress target remain unverified.

| Disjoint set of runs | Paid orders |
|---|---:|
| Original summary including smoke, both baselines, stress, spike, inventory, idempotency, duplicate, concurrent, storm, mixed and soak | 3,730 |
| Production quota probe, 20 admitted and 10 throttled | 20 |
| Delayed, invalid signature followed by valid capture, amount mismatch followed by valid capture | 4 + 4 + 4 |
| Redis, MySQL and incomplete-publication restart recovery | 1 + 1 + 1 |
| Confirmed rejection and ambiguous timeout | 0 |
| **Total across 21 completed runs** | **3,765** |

The production-limit smoke run is already in the first subtotal. The baseline repeat was a separate execution. There were 3,775 event registrations because the concurrent run registered two different IDs per payment for ten purchases. Neither retries nor extra events count as additional purchases. The total counts paid rows across isolated databases and cannot establish globally distinct buyers or IDs across runs.

**Timing clarification.** Login and BCrypt verification were inside k6 elapsed time. Infrastructure setup, fixture preparation, generation of the shared per-run BCrypt hash and pre-load outage probes were outside it. Login throughput and checkout throughput use the same elapsed interval. These results do not establish a checkout-only rate or JWT refresh capacity. The restart row's time covers only the client phase.

**Audit scope.** The original queries checked net stock by fixture title, aggregate publication and event counts, payment linkage and cart guards. They could miss absent fixture or cart rows and a redistribution of publications or event IDs across orders. The closure checks additionally enumerate products by ID, verify session counts and per-payment events, associate completed publications with orders and require the expected cart snapshots. Two fresh concurrent-event purchases and one rejected checkout passed these checks. Read-only negative controls detected an incorrect stock balance, missing cart, missing publication and incorrect second event ID. These probes are outside the historical total. The original databases were disposable, so the new checks cannot be applied retroactively. The paid-row measurements remain unchanged.

A separate production-limit probe sent two identical webhook deliveries for one purchase. It produced one registration, one completed publication and one cart guard. Like the other closure probes, it is excluded from the original total.

## Measured purchases

Smoke used 10 buyers and 2 VUs. Quota used 30 and 4. Both used production limits and all other rows used capacity limits. Baseline and its repeat used 1,000 and 8, stress 1,500 and 12, spike 16 and 16, soak 75 seconds with two paced VUs. Remaining commands used defaults. Each row started from a fresh app. Expected faults here count the deliberately induced checkout and webhook errors within k6. The Redis and MySQL probes run before k6. All listed successful runs recorded zero unexpected errors.

| Scenario | Seconds | Logins/s | Checkouts/s | Paid | Paid/s | Paid % | 409 | 429 | Expected faults | Events |
|---|---|---|---|---|---|---|---|---|---|---|
| smoke | 2.31 | 4.32 | 4.32 | 10 | 4.32 | 100.00 | 0 | 0 | 0 | 10 |
| baseline | 35.40 | 28.25 | 28.25 | 1000 | 28.25 | 100.00 | 0 | 0 | 0 | 1000 |
| stress | 45.73 | 32.80 | 32.80 | 1500 | 32.80 | 100.00 | 0 | 0 | 0 | 1500 |
| spike | 2.29 | 6.97 | 6.97 | 16 | 6.97 | 100.00 | 0 | 0 | 0 | 16 |
| inventory | 1.89 | 10.58 | 10.58 | 3 | 1.59 | 15.00 | 17 | 0 | 0 | 3 |
| idempotency | 2.01 | 2.98 | 5.96 | 6 | 2.98 | 100.00 | 0 | 0 | 0 | 6 |
| duplicate | 2.32 | 4.31 | 4.31 | 10 | 4.31 | 100.00 | 0 | 0 | 0 | 10 |
| concurrent | 2.61 | 3.83 | 3.83 | 10 | 3.83 | 100.00 | 0 | 0 | 0 | 20 |
| storm | 2.51 | 1.99 | 1.99 | 5 | 1.99 | 100.00 | 0 | 0 | 0 | 5 |
| reject | 1.16 | 0.86 | 0.86 | 0 | 0.00 | 0.00 | 0 | 0 | 1 | 0 |
| timeout | 9.99 | 0.10 | 0.10 | 0 | 0.00 | 0.00 | 0 | 0 | 1 | 0 |
| delayed | 5.77 | 0.69 | 0.69 | 4 | 0.69 | 100.00 | 0 | 0 | 0 | 4 |
| invalid | 1.68 | 2.39 | 2.39 | 4 | 2.39 | 100.00 | 0 | 0 | 4 | 4 |
| amount | 1.73 | 2.32 | 2.32 | 4 | 2.32 | 100.00 | 0 | 0 | 4 | 4 |
| redis | 1.13 | 0.88 | 0.88 | 1 | 0.88 | 100.00 | 0 | 0 | 0 | 1 |
| mysql | 1.10 | 0.91 | 0.91 | 1 | 0.91 | 100.00 | 0 | 0 | 0 | 1 |
| mixed | 2.86 | 7.00 | 7.00 | 20 | 7.00 | 100.00 | 0 | 0 | 0 | 20 |
| quota | 2.76 | 7.23 | 7.23 | 20 | 7.23 | 100.00 | 0 | 10 | 0 | 20 |
| soak | 75.50 | 1.99 | 1.99 | 150 | 1.99 | 100.00 | 0 | 0 | 0 | 150 |
| restart | 0.98 | 1.02 | 1.02 | 1 | — | 100.00 | 0 | 0 | 0 | 1 |
| repeat | 36.54 | 27.36 | 27.36 | 1000 | 27.36 | 100.00 | 0 | 0 | 0 | 1000 |

The denominator for paid percentage is logical checkout attempts. The quota run admitted 20 of 30 buyers. All admitted buyers paid. Idempotency sent 12 physical checkout requests for six purchases. WireMock observed six creates. All three inventory winners paid and 17 received the stock conflict. Duplicate used two deliveries per ID, storm 12, and concurrent used two different IDs for each payment. Each produced exactly one publication and one cart guard per paid order.

## Latency

Milliseconds, p50/p95/p99 rounded to the nearest millisecond. Capture includes valid webhook responses and duplicates. End-to-end time includes login and the final cart poll. Samples with only a few buyers reveal cold startup costs and should not be used as stable percentiles.

| Scenario | Login | Checkout | Capture | Purchase | Cart delay |
|---|---|---|---|---|---|
| smoke | 86/347/347 | 76/455/455 | 32/85/85 | 267/1297/1298 | 20/149/150 |
| baseline | 126/166/208 | 47/118/176 | 19/44/107 | 250/438/614 | 13/127/151 |
| stress | 159/242/309 | 70/144/226 | 25/59/100 | 339/551/741 | 21/143/164 |
| spike | 478/577/587 | 973/1021/1036 | 168/229/244 | 2195/2245/2284 | 107/194/225 |
| inventory | 155/419/422 | 61/702/703 | 135/135/135 | 1815/1815/1815 | 162/163/163 |
| idempotency | 106/325/325 | 96/471/473 | 42/81/81 | 321/1379/1379 | 24/158/158 |
| duplicate | 121/390/390 | 111/603/603 | 60/121/121 | 374/1612/1612 | 25/169/171 |
| concurrent | 134/628/628 | 131/533/534 | 71/115/120 | 416/1857/1861 | 29/165/169 |
| storm | 143/364/364 | 106/573/573 | 81/159/213 | 513/1601/1603 | 26/32/32 |
| reject | 328/328/328 | 432/432/432 | — | — | — |
| timeout | 340/340/340 | 9304/9304/9304 | — | — | — |
| delayed | 254/420/420 | 289/491/491 | 62/85/85 | 2885/3485/3485 | 91/159/159 |
| invalid | 198/312/312 | 293/502/502 | 55/74/74 | 838/1392/1392 | 85/149/149 |
| amount | 225/365/365 | 285/483/484 | 50/64/64 | 863/1402/1402 | 94/149/149 |
| redis | 274/274/274 | 332/332/332 | 94/94/94 | 1133/1133/1133 | 155/155/155 |
| mysql | 276/276/276 | 320/320/320 | 79/79/79 | 1099/1099/1099 | 147/147/147 |
| mixed | 100/357/359 | 90/451/453 | 36/77/77 | 350/1463/1465 | 21/171/173 |
| quota | 97/376/378 | 95/558/558 | 38/102/103 | 317/1502/1503 | 24/156/156 |
| soak | 66/88/229 | 37/66/315 | 15/33/60 | 150/235/863 | 10/19/135 |
| restart | 330/330/330 | 334/334/334 | 76/76/76 | — | — |
| repeat | 129/171/221 | 50/126/178 | 20/49/72 | 252/481/605 | 13/129/151 |

## Resource samples

CPU is summed across the isolated containers with 1,200% available. Pool is active connections as a percentage of ten. Intermittent sampling often caught idle periods on short runs. Redis µs is server command service time. Ping is Redis-local RTT. Dashes mean unavailable or inapplicable. I added ping sampling and the explicit event/customer identity assertions during the run series. Deadlock counters and WireMock request counts were added after initial smoke.

| Scenario | CPU % | MiB | Pool % | Redis µs | Ping ms | Backlog | Waits | Deadlocks |
|---|---|---|---|---|---|---|---|---|
| smoke | 101.21 | 1544.45 | 0 | 15.84 | — | 0 | 0 | — |
| baseline | 1034.57 | 1599.46 | 80 | 15.01 | — | 1 | 6 | 0 |
| stress | 1132.95 | 1623.36 | 100 | 16.96 | — | 2 | 23 | 0 |
| spike | 206.58 | 1552.46 | 0 | 9.62 | — | 0 | 5 | 0 |
| inventory | 24.09 | 1384.89 | 0 | 10.79 | — | 0 | 13 | 0 |
| idempotency | 8.88 | 1393.14 | 0 | 12.18 | — | 0 | 7 | 0 |
| duplicate | 136.9 | 1476.2 | 0 | 11.78 | — | 0 | 19 | 0 |
| concurrent | 329.96 | 1388.34 | 0 | 13.94 | — | 0 | 20 | 0 |
| storm | 165.58 | 1400.1 | 0 | 15.76 | 0.33 | 0 | 63 | 0 |
| reject | 17.33 | 1328.88 | 0 | 15.7 | 0.29 | 0 | 0 | 0 |
| timeout | 9.23 | 1367.89 | 0 | 14.11 | 0.33 | 0 | 0 | 0 |
| delayed | 15.43 | 1378.88 | 20 | 11.16 | 0.45 | 0 | 0 | 0 |
| invalid | 180.86 | 1380.55 | 0 | 9.52 | 0.38 | 0 | 0 | 0 |
| amount | 46.6 | 1363.08 | 0 | 10.94 | 0.29 | 0 | 0 | 0 |
| redis | 2.37 | 1367.26 | 0 | 12.32 | 0.38 | 0 | 0 | 0 |
| mysql | 5.32 | 1348.84 | 0 | 15.29 | 0.38 | 0 | 0 | 0 |
| mixed | 581.6 | 1387.73 | 0 | 11.99 | 0.33 | 0 | 1 | 0 |
| quota | 655.59 | 1408.75 | 0 | 12.85 | 0.38 | 0 | 1 | 0 |
| soak | 171.47 | 1482.66 | 0 | 10.7 | 0.48 | 0 | 0 | 0 |
| restart | 1.59 | 1316.64 | 0 | 9.85 | 0.14 | 0 | 1 | 0 |
| repeat | 1033.61 | 1601.2 | 80 | 16.76 | 0.29 | 0 | 15 | 0 |

## Correctness and recovery

* All successful runs drained the publication backlog. Final checks found no negative or oversold stock, duplicate keys or event registrations, contradictory terminal states, missing cart consumption, or net stock discrepancy. A paid or pending unit stayed deducted. A cancelled unit was restored. No measured deadlocks occurred.
* Confirmed rejection produced one CANCELLED/FAILED pair. Ambiguous timeout produced one pending order and one payment requiring gateway reconciliation with a reserved unit. Both had one create call, zero paid orders and zero cart guards. The pending state was intentional.
* Four bad signatures returned 401 and four signed amount mismatches returned 400. Corrected submissions all succeeded. No bad attempt persisted an event. Delayed capture succeeded after the configured two-second delay.
* Paused Redis yielded 503 on login. Paused MySQL failed the bounded health check. Each yielded a successful purchase after recovery. Neither test simulated a database crash during commit.
* The first restart attempt used a table lock that blocked checkout and caused a client timeout. The corrected harness locks only the empty cart guard index gap. One incomplete publication was observed before killing the app. Restart drained it to one completed publication and one consumed cart. The k6 interval excludes the restart. The recovery result is checked in SQL.

## Limits and next measurement

Stress sampled 1,133% CPU and a full connection pool. Compared with the first baseline it increased throughput by about 16% while p95 purchase time grew from 438 to 551 ms. Login p95 also rose from 166 to 242 ms. Sampling does not identify a single cause. Stop sustained escalation on this host. The 10,000-attempt stress preset, 500-customer spike and 60–120 minute soak were not executed. Repeat on an idle host with more headroom, add intermediate VU stages, and profile login CPU and connection acquisition before changing pool or application settings.
