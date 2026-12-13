package com.ramaking.demo.order.api;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public record OrderPaidEvent(UUID orderId, UUID customerId, long totalInPaise, Instant occurredAt,
                             List<CartItemSnapshot> cartItems) {
    public OrderPaidEvent {
        cartItems = List.copyOf(cartItems);
    }

    public OrderPaidEvent(UUID orderId, UUID customerId, long totalInPaise, Instant occurredAt) {
        this(orderId, customerId, totalInPaise, occurredAt, List.of());
    }

    public record CartItemSnapshot(UUID cartItemId, long cartItemVersion, int quantity) {
    }
}
