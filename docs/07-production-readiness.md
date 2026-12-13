# Production readiness assessment

Assessment date: 2026-12-13. This document records the G audit and separates
confirmed defects from risks that require deployment-stage decisions.

## Resolved findings

### Medium — unauthenticated operational metrics

The security chain previously ended with `anyRequest().permitAll()`, which made
all exposed Actuator endpoints public. Health remains public for liveness
checks; all other exposed Actuator endpoints now require authentication. The
regression is covered by `ActuatorSmokeTest`.

No confirmed Modulith boundary violation, external HTTP call inside a database
transaction, lock-order violation, unsafe polymorphic deserialization, or
cross-customer data-access defect was found in the read-only audit.

## Accepted risks and decisions

### High — manual financial reconciliation remains operator-only

Ambiguous gateway outcomes, late captures, failed compensation and incomplete
event publications have durable states and recovery jobs, but there is no
administrative resolution endpoint. This is intentional: automatic refunds and
unsecured administrative endpoints are not approved. Before production,
operators need an authenticated, audited reconciliation procedure or an
approved administrative control plane.

### Medium — cart semantics around checkout are unspecified

`OrderPaidEvent` carries the customer identity rather than an item-level cart
snapshot. Items added after checkout may therefore be affected by the existing
asynchronous cleanup semantics. The options are to define snapshot semantics,
version cart contents, or explicitly accept customer-level cleanup. No behavior
was invented during this audit.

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
- The resolved runtime Maven tree completed successfully with no duplicate
  runtime artifacts identified by inspection. No dependency was upgraded solely
  to remove a warning.
- Dependabot monitoring is configured for Maven and GitHub Actions. CodeQL,
  Gitleaks, Trivy and OWASP ZAP were evaluated but not executed locally because
  their binaries/actions are not available in this environment. No finding is
  claimed from an unavailable scanner. CodeQL and container scanning should be
  enabled in GitHub after confirming repository-plan policy and approved pinned
  action revisions.

## Runtime and observability

The Actuator exposure is `health,info,metrics,prometheus`; only health is
public. Structured JSON logging, trace IDs, HTTP metrics, JVM metrics and Hikari
metrics are present. Payment reconciliation, compensation recovery and event
publication failures are logged with identifiers and stack traces for operators.

The previous JFR recording observed zero virtual-thread events. That does not
prove virtual threads are disabled: the recording was taken from a runtime
without request/listener-specific thread instrumentation, and the workload may
have exercised platform-backed execution paths. The configuration flag is
enabled, but definitive per-path runtime evidence remains outstanding. No
permanent thread-model change was made.

## Coverage and mutation testing

The prior JaCoCo baseline was 88.55% line and 65.23% branch coverage across
115 passing tests. After the targeted security change, the report is 88.57%
line and 65.45% branch coverage across 116 passing tests.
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

Targeted Actuator and customer authorization tests passed. Full Maven
verification passed with 116 tests, architecture checks, Flyway validation,
JaCoCo reporting, packaging and the `batch-g` Docker build. This is a local
assessment; no deployment or remote security scan has been claimed.
