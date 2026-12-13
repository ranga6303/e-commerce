package com.ramaking.demo.cart.api;

import java.util.UUID;

/** Immutable cart item captured by checkout before payment processing begins. */
public record CartCheckoutItem(UUID cartItemId, long cartItemVersion, UUID productId, int quantity) {
}
