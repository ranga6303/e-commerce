#!/usr/bin/env bash
set -euo pipefail

project=ecommerce-performance
compose=(docker compose -p "$project" -f performance/docker-compose.yml)

"${compose[@]}" exec -T mysql mysql --protocol=tcp -uperformance_user -pperformance_password ecommerce <<'SQL'
INSERT INTO products (id, title, description, price_in_paise, stock_quantity, is_active)
VALUES (UUID_TO_BIN('00000000-0000-0000-0000-000000000001'),
        'Performance Product', 'Disposable performance fixture', 1000, 100000, TRUE)
ON DUPLICATE KEY UPDATE stock_quantity = 100000, is_active = TRUE;
SQL

echo 'Performance data prepared for the disposable environment.'
