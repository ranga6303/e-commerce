# Resilience and recovery runbook

This service does not expose an administrative endpoint for payment, inventory, or event-state mutation. Recovery is performed by the application’s transactional jobs, the Razorpay dashboard/API, and a controlled database operator runbook. Never apply a state change without confirming the provider and database records together.

## Checkout compensation

If a confirmed gateway rejection occurs after stock reservation and stock release fails, the payment is durably marked `COMPENSATION_REQUIRES_RECONCILIATION`. The checkout idempotency key remains authoritative. A repeated checkout request or the scheduled compensation recovery job retries the release in a new transaction. The order is canceled and the payment becomes `FAILED` only after the stock release succeeds. Row locks and the terminal-state check prevent duplicate restoration.

If recovery continues to fail, inspect the order, payment, and product rows and the application logs. Do not manually mark the order canceled before confirming inventory restoration.

## Ambiguous Razorpay order creation

Transport failures, timeouts, HTTP 5xx responses, and circuit-breaker failures remain `GATEWAY_ORDER_REQUIRES_RECONCILIATION` with the stable internal order UUID as `gateway_receipt`. Scheduled reconciliation searches Razorpay by that receipt. A matching amount/currency attaches the existing gateway order; an inconclusive lookup remains unresolved and can become `GATEWAY_ORDER_MANUAL_REVIEW` after the deadline. Reserved inventory is not released while gateway state is unknown.

HTTP 4xx/429 responses are confirmed gateway rejections and use compensation recovery; they are not retried as ambiguous order creation.

## Late payment capture

A capture received after local cancellation is stored as `CAPTURED_REQUIRES_RECONCILIATION` and never publishes `OrderPaidEvent` or triggers an automatic refund. The operator must reconcile the payment in Razorpay and the order/inventory records through the approved financial runbook. No unsecured application endpoint performs this action.

## Event publication recovery

Spring Modulith persists incomplete publications in `event_publication`. Listener failures leave the payment transaction committed and the publication incomplete. Restart recovery is enabled with `republish-outstanding-events-on-restart`; an operator can also use the existing `IncompleteEventPublications` recovery operation in a controlled maintenance task. Repeated delivery is idempotent and must not be replaced by a custom recovery scheduler.

## Infrastructure failures

MySQL transaction failures roll back order, payment, and inventory changes together. Redis is required for rate limiting at startup; temporary cache failures must not be treated as successful writes or used to bypass the configured failure policy. Testcontainers failure tests must use isolated containers and must never stop or alter development volumes.

## Operator limitations

There is currently no secured administrative workflow for directly resolving manual-review payments, late captures, or unresolved inventory reservations. These remain controlled operational procedures requiring provider evidence, database review, and an approved state-transition plan. Automatic refunds and unsecured admin APIs are intentionally out of scope.
