package com.ramaking.demo.cart.internal.listener;

import com.ramaking.demo.cart.internal.service.CartServiceImpl;
import com.ramaking.demo.order.api.OrderPaidEvent;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.stereotype.Component;

@Component
public class CartOrderPaidListener {

    private final CartServiceImpl cartService;

    public CartOrderPaidListener(CartServiceImpl cartService) {
        this.cartService = cartService;
    }

    @ApplicationModuleListener
    public void onOrderPaid(OrderPaidEvent event) {
        cartService.clearCart(event.customerId());
    }
}
