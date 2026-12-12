package com.ramaking.demo.order.api;

import java.time.Instant;
import java.util.UUID;

public record OrderPaidEvent(UUID orderId, UUID customerId, long totalInPaise, Instant occurredAt) {
}
