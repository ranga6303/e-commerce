package com.ramaking.demo.catalog.api;

import java.util.UUID;

public record ProductSnapshot(UUID id, String title, long priceInPaise, int stockQuantity, boolean isActive) {
}
