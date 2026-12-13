package com.ramaking.demo.cart.api;

import java.util.UUID;

public interface CartService {

    CartSummaryDto getCart(UUID customerId);

    CartSummaryDto addItem(UUID customerId, UUID productId, int quantity);

    CartSummaryDto replaceItem(UUID customerId, UUID productId, int quantity);

    void removeItem(UUID customerId, UUID productId);

    CartCheckoutSnapshot checkoutSnapshot(UUID customerId);

    void consumePaidOrderItems(UUID customerId, java.util.List<CartItemConsumption> items);
}
