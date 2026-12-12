-- Seed reference data for products
-- Using UUID_TO_BIN with fixed UUIDs for repeatability

INSERT IGNORE INTO products (id, title, description, price_in_paise, stock_quantity, is_active, created_at)
VALUES
(UUID_TO_BIN('018e1a1a-1a1a-7001-8001-000000000001'), 'Mechanical Keyboard', 'Tactile switches, RGB lighting', 499900, 25, TRUE, CURRENT_TIMESTAMP(6)),
(UUID_TO_BIN('018e1a1a-1a1a-7001-8001-000000000002'), 'Gaming Mouse', '16000 DPI sensor, ergonomic design', 299900, 50, TRUE, CURRENT_TIMESTAMP(6)),
(UUID_TO_BIN('018e1a1a-1a1a-7001-8001-000000000003'), 'UltraWide Monitor', '34-inch curved display, 144Hz refresh rate', 3499900, 10, TRUE, CURRENT_TIMESTAMP(6));
