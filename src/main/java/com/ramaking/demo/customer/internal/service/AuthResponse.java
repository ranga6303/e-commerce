package com.ramaking.demo.customer.internal.service;

import java.util.UUID;

public record AuthResponse(String token, UUID customerId, String refreshToken) {
    public AuthResponse(String token, UUID customerId) {
        this(token, customerId, null);
    }
}
