# Resilience and recovery runbook

The service exposes one narrowly scoped internal reconciliation action for attaching a gateway order after provider evidence has been verified. It requires a separate operator token, operator identity, reason, and idempotency key. It cannot mark a payment captured, issue refunds, release inventory, or arbitrarily mutate financial state. Accepted actions are recorded in `financial_reconciliation_audit`.

## Checkout compensation

If a confirmed gateway rejection occurs after stock reservation and stock release fails, the payment is durably marked `COMPENSATION_REQUIRES_RECONCILIATION`. The checkout idempotency key remains authoritative. A repeated checkout request or the scheduled compensation recovery job retries the release in a new transaction. The order is canceled and the payment becomes `FAILED` only after the stock release succeeds. Row locks and the terminal-state check prevent duplicate restoration.

If recovery continues to fail, inspect the order, payment, and product rows and the application logs. Do not manually mark the order canceled before confirming inventory restoration.

If the database is unavailable while the compensation marker is being written, the original order and payment transaction remain pending rather than being falsely marked canceled. Once the database returns, those durable rows remain eligible for controlled retry or stale-order processing. The failure window cannot prove a provider rejection after all local writes failed, so ambiguous outcomes are never auto-canceled.

## Ambiguous Razorpay order creation

Transport failures, timeouts, HTTP 5xx responses, and circuit-breaker failures remain `GATEWAY_ORDER_REQUIRES_RECONCILIATION` with the stable internal order UUID as `gateway_receipt`. Scheduled reconciliation searches Razorpay by that receipt. A matching amount/currency attaches the existing gateway order; an inconclusive lookup remains unresolved and can become `GATEWAY_ORDER_MANUAL_REVIEW` after the deadline. Reserved inventory is not released while gateway state is unknown.

HTTP 4xx/429 responses are confirmed gateway rejections and use compensation recovery; they are not retried as ambiguous order creation.

## Late payment capture

A capture received after local cancellation is stored as `CAPTURED_REQUIRES_RECONCILIATION` and never publishes `OrderPaidEvent` or triggers an automatic refund. The operator must reconcile the payment in Razorpay and the order/inventory records through the approved financial runbook. No unsecured application endpoint performs this action.

## Event publication recovery

Spring Modulith persists incomplete publications in `event_publication`. Listener failures leave the payment transaction committed and the publication incomplete. Restart recovery is enabled with `republish-outstanding-events-on-restart`; the bounded recovery job and `IncompleteEventPublications` operation retry incomplete records. The paid-order cart listener records one durable consumption row per order using an atomic insert, so repeated or concurrent recovery cannot duplicate cart side effects.

## Infrastructure failures

MySQL transaction failures roll back order, payment, and inventory changes together. Redis is required for rate limiting at startup; temporary cache failures must not be treated as successful writes or used to bypass the configured failure policy. Testcontainers failure tests must use isolated containers and must never stop or alter development volumes.

During a runtime Redis outage, catalog listing and detail can use MySQL. Order history still requires authoritative session checks. Logout and logout-all persist revocation in MySQL. Login, registration, refresh, verification, resend, password recovery, cart writes and checkout fail closed with 503. Webhooks and health bypass customer limiting. Health can report a failed Redis dependency.

The default connection and command timeouts are 500 ms each. The limiter waits at most one second per operation. Dependency failure opens a ten-second circuit. Check local worker saturation separately because rejected or expired queued work does not open that circuit. After recovery check a real limited request, then verify a revoked session still returns 401. Never clear revocations to restore service.

## Authentication and email recovery

Use the configured SMTP credentials only over required STARTTLS. The transport checks the server identity and uses 5 s connect, 10 s read and 10 s write timeouts. There is one SMTP submission per worker attempt. For failures, correlate `outboxId`, `attempt`, `failure` and `nextRetry` with the database row. A retry time uses the MySQL session clock. `exhausted` means no further automatic attempt.

* `AUTHENTICATION_FAILURE`, `TLS_FAILURE` — check runtime credentials, TLS negotiation and the certificate without printing secrets.
* `CONNECTION_FAILURE`, `TIMEOUT` — check DNS, egress and provider availability. A timeout can follow provider acceptance.
* `SENDER_REJECTION`, `RECIPIENT_REJECTION` — check the verified domain and destination in restricted provider tooling.
* `TEMPORARY_PROVIDER_FAILURE`, `OTHER_PROVIDER_FAILURE` — inspect provider status and submission history.
* `PAYLOAD_DECRYPTION_FAILURE` — verify the original encryption key is available before retrying.

An SMTP acceptance event with `recovered=true` follows earlier attempts. Check the committed `sent_at` and the provider's submission count separately. Acceptance does not prove inbox delivery. Do not manually update status or resend while an eligible verification message is pending.

Follow the [V10 coordinated upgrade](07-production-readiness.md#v10-coordinated-authentication-deployment). Refresh replay commits family revocation even when the caller receives 401. Clients must serialize rotation and sign in again after replay.

SMTP delivery uses at-least-once processing with bounded retries. If a worker dies after acceptance but before committing completion, delivery can repeat. The message key is a hint only. Check pending age, attempts and last error without printing message bodies. Restore SMTP, verify that due work completes and investigate exhausted or stranded rows before manual retries. Check token validity before resending. Expired links may still be mailed.

Encrypted outbox bodies persist after successful delivery. No automatic purge is implemented. Restrict access to rows and backups, maintain the separate encryption key for pending messages, and establish retention, deletion and key-rotation procedures before deployment.

## Operator limitations

The internal workflow currently resolves only verified ambiguous gateway-order attachments. Late captures remain `CAPTURED_REQUIRES_RECONCILIATION` and require provider/database review; the endpoint does not provide automatic refunds or arbitrary payment-state changes. Deployment must place it behind the separate `OPERATOR_TOKEN` and an audited gateway or identity-control boundary.
