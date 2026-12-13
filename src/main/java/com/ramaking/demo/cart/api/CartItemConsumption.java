package com.ramaking.demo.cart.api;

import java.util.UUID;

public record CartItemConsumption(UUID cartItemId, long cartItemVersion, int quantity) {
}
