ALTER TABLE order_items
    ADD COLUMN cart_item_id BINARY(16) NULL,
    ADD COLUMN cart_item_version BIGINT NULL,
    ADD INDEX idx_order_items_cart_snapshot (cart_item_id, cart_item_version);
