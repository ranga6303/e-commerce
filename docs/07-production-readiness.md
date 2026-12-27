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
  The file must be removed from tracking; history rewriting requires explicit
  approval because the remote is no longer empty.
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

The prior JaCoCo baseline was 88.55% line and 65.23% branch coverage across
115 passing tests. The final G.3 report is 86.40% line coverage (1,493/1,728)
and 64.14% branch coverage (381/594) across 125 passing tests. The denominator
changed because the authentication lifecycle code is included; dedicated
forgot/reset, provider-failure and multi-instance authentication coverage is
still a follow-up gap.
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
MySQL. Rotation is single-use, reuse revokes the customer's sessions, and
logout revocation is shared through Redis with fail-closed authenticated-request
behavior when the revocation store is unavailable.

Verification and reset messages are written transactionally to the email
outbox and delivered through the provider-independent `EmailSender` adapter.
The local adapter logs only recipient/subject metadata; the optional SMTP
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
behavior and revokes the session family. Full Mailpit, provider-failure,
multi-instance, and Redis restart execution require Docker and remain explicit
verification tasks when that disposable infrastructure is available. The
existing V8-to-V9 migration remains additive and does not verify historical
customers.
