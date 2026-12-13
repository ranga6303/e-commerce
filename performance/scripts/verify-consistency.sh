#!/usr/bin/env bash
set -euo pipefail

project=ecommerce-performance
compose=(docker compose -p "$project" -f performance/docker-compose.yml)
"${compose[@]}" exec -T mysql mysql --protocol=tcp -uperformance_user -pperformance_password ecommerce --batch --skip-column-names <<'SQL'
SELECT 'negative_stock', COUNT(*) FROM products WHERE stock_quantity < 0
UNION ALL
SELECT 'duplicate_idempotency_groups', COUNT(*) FROM (
  SELECT customer_id, idempotency_key FROM orders
  WHERE idempotency_key IS NOT NULL
  GROUP BY customer_id, idempotency_key HAVING COUNT(*) > 1
) duplicates
UNION ALL
SELECT 'contradictory_order_payment_states', COUNT(*) FROM payments p JOIN orders o ON p.order_id = o.id
WHERE (o.status = 'PAID' AND p.status <> 'CAPTURED')
   OR (o.status = 'PENDING_PAYMENT' AND p.status = 'CAPTURED')
UNION ALL
SELECT 'processed_event_duplicates', COUNT(*) FROM (
  SELECT provider, event_id FROM processed_webhook_events
  GROUP BY provider, event_id HAVING COUNT(*) > 1
) events;
SQL
