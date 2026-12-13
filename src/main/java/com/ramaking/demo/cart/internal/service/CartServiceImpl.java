package com.ramaking.demo.cart.internal.service;

import com.ramaking.demo.cart.api.CartItemDto;
import com.ramaking.demo.cart.api.CartService;
import com.ramaking.demo.cart.api.CartSummaryDto;
import com.ramaking.demo.cart.api.CartCheckoutItem;
import com.ramaking.demo.cart.api.CartCheckoutSnapshot;
import com.ramaking.demo.cart.api.CartItemConsumption;
import com.ramaking.demo.cart.internal.entity.CartItem;
import com.ramaking.demo.cart.internal.entity.ShoppingCart;
import com.ramaking.demo.cart.internal.repository.ShoppingCartRepository;
import com.ramaking.demo.catalog.api.ProductCatalogService;
import com.ramaking.demo.catalog.api.ProductSnapshot;
import com.ramaking.demo.common.exception.ResourceNotFoundException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.HashSet;
import java.util.UUID;
import java.util.stream.Collectors;

@Service
public class CartServiceImpl implements CartService {

    private final ShoppingCartRepository shoppingCartRepository;
    private final ProductCatalogService productCatalogService;

    public CartServiceImpl(ShoppingCartRepository shoppingCartRepository, ProductCatalogService productCatalogService) {
        this.shoppingCartRepository = shoppingCartRepository;
        this.productCatalogService = productCatalogService;
    }

    @Override
    @Transactional(readOnly = true)
    public CartSummaryDto getCart(UUID customerId) {
        return toSummary(shoppingCartRepository.findByCustomerId(customerId).orElse(null));
    }

    @Override
    @Transactional
    public CartSummaryDto addItem(UUID customerId, UUID productId, int quantity) {
        if (quantity < 1) {
            throw new IllegalArgumentException("Quantity must be positive");
        }
        if (productCatalogService.getProductSnapshots(java.util.Set.of(productId)).isEmpty()) {
            throw new ResourceNotFoundException("Product not found");
        }
        ShoppingCart cart = shoppingCartRepository.findByCustomerId(customerId)
                .orElseGet(() -> new ShoppingCart(customerId));
        cart.addOrIncrease(productId, quantity);
        return toSummary(shoppingCartRepository.save(cart));
    }

    @Override
    @Transactional
    public CartSummaryDto replaceItem(UUID customerId, UUID productId, int quantity) {
        if (quantity < 1) {
            throw new IllegalArgumentException("Quantity must be positive");
        }
        if (productCatalogService.getProductSnapshots(java.util.Set.of(productId)).isEmpty()) {
            throw new ResourceNotFoundException("Product not found");
        }
        ShoppingCart cart = shoppingCartRepository.findByCustomerId(customerId)
                .orElseThrow(() -> new ResourceNotFoundException("Cart item not found"));
        if (!cart.replaceQuantity(productId, quantity)) {
            throw new ResourceNotFoundException("Cart item not found");
        }
        return toSummary(shoppingCartRepository.save(cart));
    }

    @Override
    @Transactional
    public void removeItem(UUID customerId, UUID productId) {
        shoppingCartRepository.findByCustomerId(customerId).ifPresent(cart ->
                cart.getItems().removeIf(item -> item.getProductId().equals(productId)));
    }

    @Transactional
    public void clearCart(UUID customerId) {
        shoppingCartRepository.findByCustomerId(customerId).ifPresent(cart -> cart.getItems().clear());
    }

    @Override
    @Transactional(readOnly = true)
    public CartCheckoutSnapshot checkoutSnapshot(UUID customerId) {
        ShoppingCart cart = shoppingCartRepository.findByCustomerId(customerId).orElse(null);
        if (cart == null) {
            return new CartCheckoutSnapshot(customerId, java.util.List.of());
        }
        return new CartCheckoutSnapshot(customerId, cart.getItems().stream()
                .map(item -> new CartCheckoutItem(item.getId(), item.getVersion() == null ? 0L : item.getVersion(),
                        item.getProductId(), item.getQuantity()))
                .toList());
    }

    @Override
    @Transactional
    public void consumePaidOrderItems(UUID customerId, java.util.List<CartItemConsumption> snapshots) {
        if (snapshots.isEmpty()) {
            return;
        }
        shoppingCartRepository.findByCustomerId(customerId).ifPresent(cart ->
                cart.getItems().removeIf(item -> snapshots.stream().anyMatch(snapshot ->
                        snapshot.cartItemId().equals(item.getId())
                                && snapshot.cartItemVersion() == (item.getVersion() == null ? 0L : item.getVersion())
                                && snapshot.quantity() == item.getQuantity())));
    }

    private CartSummaryDto toSummary(ShoppingCart cart) {
        if (cart == null || cart.getItems().isEmpty()) {
            return new CartSummaryDto(cart == null ? null : cart.getId(), java.util.List.of(), 0L);
        }
        var snapshots = productCatalogService.getProductSnapshots(cart.getItems().stream()
                .map(CartItem::getProductId).collect(Collectors.toCollection(HashSet::new)));
        var items = cart.getItems().stream().map(item -> {
            ProductSnapshot product = snapshots.get(item.getProductId());
            if (product == null) {
                throw new ResourceNotFoundException("Product not found");
            }
            long subtotal = product.priceInPaise() * item.getQuantity();
            return new CartItemDto(product.id(), product.title(), product.priceInPaise(), item.getQuantity(), subtotal);
        }).toList();
        return new CartSummaryDto(cart.getId(), items, items.stream().mapToLong(CartItemDto::subtotalInPaise).sum());
    }
}
