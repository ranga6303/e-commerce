package com.ramaking.demo.customer.api;

import java.util.UUID;

public record CustomerInfo(UUID id, String name, String email, String defaultAddress) {
}
