package com.ramaking.demo.cart.api;

import java.util.List;
import java.util.UUID;

public record CartSummaryDto(UUID cartId, List<CartItemDto> items, long totalInPaise) {

    public CartSummaryDto {
        items = List.copyOf(items);
    }
}
