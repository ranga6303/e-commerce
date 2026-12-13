package com.ramaking.demo.cart.internal.controller;

import com.ramaking.demo.cart.api.CartService;
import com.ramaking.demo.cart.api.CartSummaryDto;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

@RestController
@RequestMapping("/api/v1/cart")
public class CartController {

    private final CartService cartService;

    public CartController(CartService cartService) {
        this.cartService = cartService;
    }

    @GetMapping
    CartSummaryDto getCart(@AuthenticationPrincipal UUID customerId) {
        return cartService.getCart(customerId);
    }

    @PostMapping("/items")
    CartSummaryDto addItem(@AuthenticationPrincipal UUID customerId,
                           @Valid @RequestBody AddCartItemRequest request) {
        return cartService.addItem(customerId, request.productId(), request.quantity());
    }

    @PutMapping("/items/{productId}")
    CartSummaryDto replaceItem(@AuthenticationPrincipal UUID customerId,
                               @PathVariable UUID productId,
                               @Valid @RequestBody ReplaceCartItemRequest request) {
        return cartService.replaceItem(customerId, productId, request.quantity());
    }

    @DeleteMapping("/items/{productId}")
    ResponseEntity<Void> removeItem(@AuthenticationPrincipal UUID customerId, @PathVariable UUID productId) {
        cartService.removeItem(customerId, productId);
        return ResponseEntity.noContent().build();
    }

    public record AddCartItemRequest(UUID productId, @Min(1) int quantity) {
    }

    public record ReplaceCartItemRequest(@Min(1) int quantity) {
    }
}
