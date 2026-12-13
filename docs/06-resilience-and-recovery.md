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

## Operator limitations

The internal workflow currently resolves only verified ambiguous gateway-order attachments. Late captures remain `CAPTURED_REQUIRES_RECONCILIATION` and require provider/database review; the endpoint does not provide automatic refunds or arbitrary payment-state changes. Deployment must place it behind the separate `OPERATOR_TOKEN` and an audited gateway or identity-control boundary.
