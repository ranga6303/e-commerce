package com.ramaking.demo.cart.api;

import java.util.UUID;

public record CartItemDto(UUID productId, String title, long unitPriceInPaise, int quantity, long subtotalInPaise) {
}
