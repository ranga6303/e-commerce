-- The driver wraps these statements in START TRANSACTION READ ONLY.
WITH RECURSIVE fixture_numbers(n) AS (
 SELECT 0 UNION ALL SELECT n+1 FROM fixture_numbers WHERE n+1 < @products
), publications AS (
 SELECT event_type,completion_date,serialized_event FROM event_publication
 UNION ALL
 SELECT event_type,completion_date,serialized_event FROM event_publication_archive
)
SELECT 'orders', COUNT(*) FROM orders
UNION ALL SELECT 'sessions', COUNT(*) FROM auth_sessions
UNION ALL SELECT 'buyers', COUNT(DISTINCT customer_id) FROM auth_sessions
UNION ALL SELECT 'paid', COUNT(*) FROM orders WHERE status='PAID'
UNION ALL SELECT 'pending', COUNT(*) FROM orders WHERE status='PENDING_PAYMENT'
UNION ALL SELECT 'cancelled', COUNT(*) FROM orders WHERE status='CANCELLED'
UNION ALL SELECT 'reconcile', COUNT(*) FROM payments WHERE status LIKE '%RECONCILIATION%'
UNION ALL SELECT 'events', COUNT(*) FROM processed_webhook_events
UNION ALL SELECT 'guards', COUNT(*) FROM paid_order_cart_consumption
UNION ALL SELECT 'publications', COUNT(*) FROM publications
UNION ALL SELECT 'bad_publications', COUNT(*) FROM orders o LEFT JOIN (
 SELECT UUID_TO_BIN(JSON_UNQUOTE(JSON_EXTRACT(serialized_event,'$.orderId'))) order_id, COUNT(*) copies
 FROM publications WHERE completion_date IS NOT NULL AND event_type='com.ramaking.demo.order.api.OrderPaidEvent'
 GROUP BY order_id
) pub ON pub.order_id=o.id WHERE o.status='PAID' AND COALESCE(pub.copies,0)<>1
UNION ALL SELECT 'bad_keys', COUNT(*) FROM (
 SELECT customer_id,idempotency_key FROM orders GROUP BY customer_id,idempotency_key HAVING COUNT(*)<>1
) d
UNION ALL SELECT 'bad_events', COUNT(*) FROM (
 SELECT provider,event_id FROM processed_webhook_events GROUP BY provider,event_id HAVING COUNT(*)<>1
) e
UNION ALL SELECT 'bad_registration',COUNT(*) FROM processed_webhook_events e
 LEFT JOIN payments p ON e.payment_id=p.id
 WHERE e.processed_at IS NULL OR p.id IS NULL OR p.status<>'CAPTURED' OR e.event_id LIKE '%!_bad' ESCAPE '!'
 OR e.provider<>'RAZORPAY' OR e.event_type<>'payment.captured' OR COALESCE(e.processing_outcome,'')<>'CAPTURED'
UNION ALL SELECT 'bad_event_set', COUNT(*) FROM (
 SELECT p.id FROM payments p LEFT JOIN processed_webhook_events e ON e.payment_id=p.id
 WHERE p.status='CAPTURED' GROUP BY p.id,p.razorpay_payment_id
 HAVING COUNT(e.id)<>@events_per_payment
 OR SUM(e.event_id=CONCAT('evt_',SUBSTRING(p.razorpay_payment_id,5)))<>1
 OR SUM(e.event_id=CONCAT('evt_',SUBSTRING(p.razorpay_payment_id,5),'_again'))<>@events_per_payment-1
) wrong_events
UNION ALL SELECT 'bad_identity',COUNT(*) FROM orders o JOIN payments p ON p.order_id=o.id
 LEFT JOIN auth_sessions s ON s.customer_id=o.customer_id
 WHERE s.id IS NULL OR RIGHT(o.idempotency_key,12)<>RIGHT(BIN_TO_UUID(o.customer_id),12)
 OR (o.status='PAID' AND p.razorpay_payment_id<>CONCAT('pay_',CAST(RIGHT(o.idempotency_key,12) AS UNSIGNED)))
UNION ALL SELECT 'bad_state', COUNT(*) FROM orders o LEFT JOIN payments p ON p.order_id=o.id
 LEFT JOIN paid_order_cart_consumption g ON g.order_id=o.id
 LEFT JOIN processed_webhook_events e ON e.event_id=p.razorpay_event_id AND e.payment_id=p.id
 WHERE p.id IS NULL OR p.amount_in_paise<>1000 OR o.total_in_paise<>1000 OR NOT (
  (o.status='PAID' AND p.status='CAPTURED' AND p.razorpay_payment_id IS NOT NULL
   AND e.id IS NOT NULL AND g.order_id IS NOT NULL AND g.customer_id=o.customer_id
   AND p.razorpay_order_id IS NOT NULL AND p.razorpay_order_id=CONCAT('order_',BIN_TO_UUID(o.id)))
  OR (o.status='PENDING_PAYMENT' AND p.status='GATEWAY_ORDER_REQUIRES_RECONCILIATION' AND g.order_id IS NULL)
  OR (o.status='CANCELLED' AND p.status='FAILED' AND g.order_id IS NULL))
UNION ALL SELECT 'bad_items',COUNT(*) FROM orders o LEFT JOIN (
 SELECT order_id,SUM(quantity) units,SUM(price_at_purchase_in_paise*quantity) total FROM order_items GROUP BY order_id
) i ON i.order_id=o.id WHERE i.units IS NULL OR i.units<>1 OR i.total<>o.total_in_paise
UNION ALL SELECT 'bad_carts',COUNT(*) FROM orders o JOIN order_items i ON i.order_id=o.id
 LEFT JOIN shopping_carts c ON c.customer_id=o.customer_id
 LEFT JOIN cart_items ci ON ci.cart_id=c.id
 WHERE c.id IS NULL OR i.cart_item_id IS NULL OR i.cart_item_version IS NULL
 OR i.product_id<>UUID_TO_BIN(CONCAT('00000000-0000-4000-8000-',LPAD(MOD(CAST(RIGHT(o.idempotency_key,12) AS UNSIGNED),@products),12,'0')))
 OR (o.status='PAID' AND ci.id IS NOT NULL)
 OR (o.status<>'PAID' AND (ci.id IS NULL OR ci.id<>i.cart_item_id OR ci.version<>i.cart_item_version
     OR ci.product_id<>i.product_id OR ci.quantity<>i.quantity))
UNION ALL SELECT 'bad_negative_stock',COUNT(*) FROM products WHERE stock_quantity<0
UNION ALL SELECT 'bad_inventory',COUNT(*) FROM fixture_numbers f
 LEFT JOIN products p ON p.id=UUID_TO_BIN(CONCAT('00000000-0000-4000-8000-',LPAD(f.n,12,'0')))
 LEFT JOIN (
 SELECT i.product_id, SUM(IF(o.status IN ('PAID','PENDING_PAYMENT'), i.quantity,0)) reserved_qty
 FROM order_items i JOIN orders o ON o.id=i.order_id GROUP BY i.product_id
) r ON p.id=r.product_id
 WHERE p.id IS NULL OR p.stock_quantity+COALESCE(r.reserved_qty,0)<>@initial;
SELECT VARIABLE_NAME, VARIABLE_VALUE FROM performance_schema.global_status
 WHERE VARIABLE_NAME='Innodb_row_lock_waits';
SELECT NAME, COUNT FROM information_schema.innodb_metrics WHERE NAME='lock_deadlocks' AND STATUS='enabled'
