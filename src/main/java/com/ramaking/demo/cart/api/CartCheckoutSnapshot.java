package com.ramaking.demo.cart.api;

import java.util.List;
import java.util.UUID;

/** Immutable checkout input; later cart mutations must not alter this snapshot. */
public record CartCheckoutSnapshot(UUID customerId, List<CartCheckoutItem> items) {
    public CartCheckoutSnapshot {
        items = List.copyOf(items);
    }
}
