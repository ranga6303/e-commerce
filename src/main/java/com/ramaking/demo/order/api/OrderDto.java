package com.ramaking.demo.order.api;

import java.time.Instant;
import java.util.UUID;

public record OrderDto(UUID orderId,
                       String status,
                       String razorpayOrderId,
                       long amountInPaise,
                       String currency,
                       String razorpayKeyId,
                       Instant createdAt) {
}
