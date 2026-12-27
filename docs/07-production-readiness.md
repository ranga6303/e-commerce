# Production readiness assessment

Assessment date: 2026-12-13. This document records the G audit and separates
confirmed defects from risks that require deployment-stage decisions.

## Resolved findings

### Resolved — operational metrics exposed to customer JWTs

The Actuator boundary now leaves only `/actuator/health` public. Metrics and
Prometheus require the deployment-only `ACTUATOR_TOKEN` in
`X-Operational-Token`; an ordinary customer JWT is rejected. This avoids
creating an administrator identity system while keeping legitimate monitoring
access possible. The regression is covered by `ActuatorSmokeTest`.

No confirmed Modulith boundary violation, external HTTP call inside a database
transaction, lock-order violation, unsafe polymorphic deserialization, or
cross-customer data-access defect was found in the read-only audit.

## Accepted risks and decisions

### Resolved with bounded scope — manual financial reconciliation

`POST /internal/operations/payments/{paymentId}/gateway-order` accepts only
provider-verified gateway evidence and requires a separate operator token,
operator identity, reason, and idempotency key. Each accepted operation is
audited. It cannot mark captures, issue refunds, release inventory, or bypass
state validation. Late captures and unresolved inventory still require a
deployment-stage operator workflow with provider evidence.

### Resolved — cart semantics around checkout

Checkout now persists an immutable cart-item ID/version/quantity snapshot on
each order item. The paid-order listener consumes only unchanged snapshot rows;
items added later, removed and re-added items, and quantities changed after
checkout are preserved. Cleanup is idempotent and failed/cancelled orders do
not consume cart rows. V6 adds the nullable snapshot columns without changing
previous migrations.

### Medium — rate-limit identity depends on the servlet remote address

Product requests use the request remote address and checkout requests use the
authenticated customer identity. Deployments behind a proxy must configure a
trusted proxy boundary before adopting forwarded-address handling; blindly
trusting `X-Forwarded-For` would create a bypass.

### Low — operational request limits and CORS policy

Pagination limits are bounded and request DTOs are validated. There is no
application CORS policy because the service is intended for same-origin or
controlled server clients. A browser-facing deployment must choose an explicit
allow-list before enabling cross-origin access. Request-body size limits remain
a deployment/server configuration requirement.

## Security and dependency audit

- JWT signatures, expiration and subject UUID parsing are validated by the
  existing security tests; passwords use BCrypt.
- Webhook signatures are verified against the raw body, event IDs are durable
  and unique, and duplicate delivery is idempotent.
- Spring Security default response headers remain enabled; no permissive CORS
  configuration was found.
- The production image runs as UID 10001 and contains no application source,
  `.env` file or development volume.
- Trivy identified two high-severity Spring Boot Actuator CVEs in 3.4.0;
  Spring Boot was upgraded to 3.5.12, the first version reported by the
  scanner as fixed. The image scan is performed from a Docker-saved tarball,
  not through a privileged scanner container.
- Dependabot monitoring is configured for Maven and GitHub Actions. CodeQL,
  Gitleaks, Trivy and OWASP ZAP require the results below; no unavailable
  scanner is represented as passed.

### Scanner evidence and limitations

- Gitleaks `v8.24.2` ran against reachable history in a disposable container
  and found one historical `generic-api-key` match in tracked generated
  `app.log` (commit `a6de769`). The value is intentionally not reproduced.
  The file is no longer tracked. Review and rotate any affected credential.
  History rewriting requires explicit approval.
- Trivy `0.58.1` filesystem scanning after the Spring Boot fix reports zero
  vulnerabilities and zero secrets. The final `batch-g1` image scan, run from
  a Docker-saved tarball with OS-package and secret scanners, reports zero
  high/critical vulnerabilities and zero secrets. A broader Java-library image
  scan timed out while walking a layer; Maven dependency scanning remains the
  authoritative Java-library result. The initial scan also reported a low
  Dockerfile `HEALTHCHECK` recommendation, accepted because the minimal
  runtime image has no HTTP probe utility. Trivy emitted a non-fatal cloud
  policy parser warning.
- CodeQL and ZAP were not silently skipped: local binaries/actions are not
  available in this environment. CodeQL requires a GitHub workflow and plan
  check; ZAP requires the disposable profile to be running. Their status is
  unverified, not passed.

## Runtime and observability

The Actuator exposure is `health,info,metrics,prometheus`; only health is
public and operational endpoints require `ACTUATOR_TOKEN`. Prometheus uses a
runtime `bearer_token_file` from a Compose secret and sends the token as a
Bearer credential. Structured JSON
logging, trace IDs, HTTP metrics, JVM metrics and Hikari metrics are present.
Payment reconciliation, compensation recovery and event publication failures
are logged with identifiers and stack traces for operators. A bounded periodic
job resubmits incomplete Modulith publications and records run/failure metrics;
listeners remain idempotent. Paid-order cart consumption also has a durable
per-order guard for concurrent resubmission safety.

The previous JFR recording observed zero virtual-thread events. That does not
prove virtual threads are disabled: the recording was taken from a runtime
without request/listener-specific thread instrumentation, and the workload may
have exercised platform-backed execution paths. No direct G.2 diagnostics were
added for HTTP, scheduler, Modulith listener, Razorpay, or custom-executor
paths, so their runtime thread types remain unverified. No permanent
thread-model change was made.

## Coverage and mutation testing

The G.3.2 single-session JaCoCo report covers 1,650/1,866 lines (88.42%)
and 444/680 branches (65.29%). The authentication subset covers 389/431
lines (90.26%) and 85/118 branches (72.03%). It comprises AuthController,
customer internal services including email, the JWT filter, provider and
properties, and AccessTokenRevocationStore.
PIT mutation testing was not executed: the local PIT tool is unavailable and
unrestricted mutation testing would be inappropriate for this integration-test
suite. A future targeted run should cover payment, checkout, inventory and
webhook services only after Java 21/25 and Testcontainers compatibility is
confirmed.

## Operational requirements before production

- Provide secret management for MySQL, JWT and Razorpay values; never use the
  test placeholders.
- Establish encrypted MySQL backups, restore drills, retention and point-in-
  time recovery appropriate to the order/payment data.
- Monitor Actuator health, HTTP 5xx/429 rates and latency, Hikari active/idle/
  pending connections, Redis availability, failed compensation, manual-review
  payments, incomplete event publications and scheduler failures.
- Define alert thresholds and an audited operator runbook for ambiguous gateway
  creation, late capture, compensation failure and reserved inventory.
- Configure trusted proxy address handling, request-size limits, TLS, network
  policies and authenticated metrics scraping at the deployment boundary.
- Confirm the GitHub security plan and enable pinned CodeQL, Gitleaks and Trivy
  jobs without uploading credentials, `.env` files or database dumps.

## Verification status

Targeted Actuator, checkout, paid-event and concurrency tests passed. A
disposable application plus Prometheus probe reported the target `up` while
unauthenticated metrics returned 401. `./mvnw -B -ntp verify` passed with 125
tests, Flyway validated V1 through V9, and the `batch-g3` Docker image built
successfully. The direct runtime thread diagnostic, CodeQL remote workflow
execution, ZAP scan, and PIT mutation run remain unverified or deferred.

## Authentication lifecycle requirements

Batch G.3 adds V9 authentication tables and an explicit `email_verified` state.
New registrations do not receive unrestricted access until verification. Access
tokens are short-lived JWTs with issuer and audience claims; refresh sessions
use cryptographically random opaque tokens whose SHA-256 hashes are stored in
MySQL. Rotation is single-use. From V10, replay revokes the affected login
family. Logout persists revocation in MySQL. Redis accelerates rejection,
and a miss or Redis outage falls back to the authoritative MySQL check.

During a runtime limiter outage, catalog reads can proceed and product detail
falls back to MySQL on cache connection errors or timeouts. Order history
still requires a valid session. Logout and logout-all can reach durable
revocation. Other authentication actions, cart writes and checkout return
503. Cart writes check Redis availability without spending a checkout token.
Health and payment webhooks bypass the customer limiter. Health can still
report Redis down. Exhausted buckets return 429. Local queue rejection or
expiry before dispatch does not open the Redis circuit. An unsuccessful
dependency call or in-flight deadline opens it for 10 seconds by default.

Verification and reset messages are written transactionally to the email
outbox and delivered through the provider-independent `EmailSender` adapter.
The local adapter logs a generic notice without addresses or content. The SMTP
adapter supports a disposable Mailpit profile. Outbox payloads use AES-GCM with
the separate `EMAIL_ENCRYPTION_KEY`, are selected with `FOR UPDATE SKIP LOCKED`,
and retry with bounded exponential backoff. A provider `message_key` is passed
as an idempotency hint; an ambiguous provider timeout is still at-least-once
unless the provider honors that key. Production must configure `PUBLIC_APP_URL`,
sender settings, and key rotation/retention procedures. Historical customer
rows remain unverified until an approved evidence-based migration process is
defined.

### Batch G.3 authentication review follow-up

The focused review fixed durable revocation fallback, refresh-rotation access
revocation, BCrypt byte-boundary validation, trusted-origin checks, dedicated
email encryption, and concurrent outbox claiming. The legitimate concurrency
policy is one successful refresh per token; token reuse is malicious/replay
behavior and revokes the session family. The V8-to-V9 migration remains
additive and does not verify historical customers.

### V10 coordinated authentication deployment

V10 adds an indexed BINARY(16) family_id to auth_sessions, initializes each
existing row from its own id and makes the column mandatory. V9 recorded no
rotation lineage. Pre-upgrade tokens therefore cannot identify descendants
created before the upgrade. Expiry and revocation markers are preserved.
New rotations inherit their parent's family. Reuse revokes that family even
when a second request was accidental. Clients should serialize refreshes.

1. Rehearse on a restored backup. Allow for the table update, index build
   and MySQL metadata locks. Take a recoverable backup before cutover.
2. Drain traffic and stop all V9 writers before migration. Older binaries
   omit family_id on insert and cannot issue sessions against V10. Do not
   use a mixed-version rolling deployment.
3. Start one upgraded instance with traffic gated. Verify Flyway success,
   no null family IDs, and unchanged session counts and revocation markers.
   MySQL DDL can commit independently. Inspect any partial migration before
   retrying and keep writes stopped.
4. Start the other upgraded instances with the same signing and encryption
   configuration. Check readiness, login, cross-node refresh and logout
   before reopening traffic.
5. Prefer a forward fix after cutover. An application-only downgrade to V9
   is unsafe. A coordinated restore must account for subsequent financial
   writes and revocations so it cannot resurrect sessions or lose orders.

The disposable two-JVM check in `scripts/verify-multi-instance.py` exercises
replay isolation, shared limits and worker recovery before SMTP acceptance.
It does not establish exactly-once delivery after an ambiguous SMTP result.

### G.3.2 final local acceptance

- Maven verify passed 148 tests with no failures, errors or skips, including
  architecture and seven Flyway tests. The Redis outage test rejected revoked
  access in 510 ms. All 12 independent-JVM scenarios passed, including shared
  limits and recovery after interrupting an outbox worker. Mailpit confirmed
  verification and reset delivery and SMTP retry recovery.
- Built `minimal-ecommerce-service:batch-g3-final` from `deploy/docker/Dockerfile`.
  The layered Spring Boot 3.5.12 application launched DemoApplication as UID
  10001 against disposable MySQL 8.4 and Redis 7.4. Flyway applied V1–V10 and
  the repeatable seed. Health returned HTTP 200 UP. SIGTERM completed in
  1.01 seconds with exit 143, graceful web shutdown, JPA closure, Hikari
  shutdown, no logged errors and both dependencies still responsive.
- Separately, Surefire reached its 30-second fork exit limit after tests.
  The Spring context destruction hook was waiting for Hikari while Modulith
  queried incomplete publications. Several test contexts share static containers
  registered as Spring beans. The dump does not establish whether another
  context or Testcontainers stopped MySQL first. Test teardown ordering remains
  unresolved. Recovery and shutdown diagnostics remain enabled.
- Trivy 0.58.1 secret-only scans reported zero findings on the filesystem and
  saved final image. No .env files or application key files were found in the
  layers. Vulnerability scans were incomplete. Database downloads from the
  mirror and GHCR hit bounded timeouts (exit 124). Earlier G.1 results do not
  cover this release. Gitleaks 8.24.2 found the historical app.log match above
  in 38 commits before acceptance commits.
- Before deployment, repeat vulnerability scans with current databases, review
  the historical match, pass remote CI, coordinate V10 and verify backups.
  Supply separate managed signing and outbox keys, trusted origins, TLS,
  production SMTP and sender configuration, monitoring and an approved
  historical account verification process. Establish an encrypted payload
  purge policy. Registration responses can distinguish duplicate addresses.
  Payment verification used sandbox infrastructure.
