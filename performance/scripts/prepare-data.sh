#!/usr/bin/env bash
set -euo pipefail

project=ecommerce-performance
compose=(docker compose -p "$project" -f performance/docker-compose.yml)
stock_quantity="${PERF_STOCK_QUANTITY:-100000}"

case "$stock_quantity" in
  ''|*[!0-9]*) echo 'PERF_STOCK_QUANTITY must be a non-negative integer' >&2; exit 2 ;;
esac

"${compose[@]}" exec -T mysql mysql --protocol=tcp -uperformance_user -pperformance_password ecommerce \
  --binary-mode --execute "INSERT INTO products (id, title, description, price_in_paise, stock_quantity, is_active)
VALUES (UUID_TO_BIN('00000000-0000-0000-0000-000000000001'),
        'Performance Product', 'Disposable performance fixture', 1000, ${stock_quantity}, TRUE)
ON DUPLICATE KEY UPDATE stock_quantity = ${stock_quantity}, is_active = TRUE;"

echo "Performance data prepared for the disposable environment (stock=${stock_quantity})."
