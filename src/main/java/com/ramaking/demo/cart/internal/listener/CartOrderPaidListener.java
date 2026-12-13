package com.ramaking.demo.cart.internal.listener;

import com.ramaking.demo.cart.internal.service.CartServiceImpl;
import com.ramaking.demo.cart.api.CartItemConsumption;
import com.ramaking.demo.order.api.OrderPaidEvent;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.stereotype.Component;
import org.springframework.jdbc.core.JdbcTemplate;

@Component
public class CartOrderPaidListener {

    private final CartServiceImpl cartService;
    private final JdbcTemplate jdbcTemplate;

    public CartOrderPaidListener(CartServiceImpl cartService, JdbcTemplate jdbcTemplate) {
        this.cartService = cartService;
        this.jdbcTemplate = jdbcTemplate;
    }

    @ApplicationModuleListener
    public void onOrderPaid(OrderPaidEvent event) {
        int inserted = jdbcTemplate.update(
                "INSERT INTO paid_order_cart_consumption (order_id, customer_id) VALUES (UUID_TO_BIN(?), UUID_TO_BIN(?)) "
                        + "ON DUPLICATE KEY UPDATE order_id = order_id",
                event.orderId().toString(), event.customerId().toString());
        if (inserted == 0) {
            return;
        }
        cartService.consumePaidOrderItems(event.customerId(), event.cartItems().stream()
                .map(item -> new CartItemConsumption(item.cartItemId(), item.cartItemVersion(), item.quantity()))
                .toList());
    }
}
