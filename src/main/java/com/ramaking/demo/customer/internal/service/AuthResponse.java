package com.ramaking.demo.customer.internal.service;

import java.util.UUID;

public record AuthResponse(String token, UUID customerId) {
}
