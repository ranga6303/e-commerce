package com.ramaking.demo.cart.internal.entity;

import com.ramaking.demo.common.persistence.BaseEntity;
import com.ramaking.demo.common.persistence.BinaryUuidConverter;
import jakarta.persistence.CascadeType;
import jakarta.persistence.Column;
import jakarta.persistence.Convert;
import jakarta.persistence.Entity;
import jakarta.persistence.OneToMany;
import jakarta.persistence.Table;

import java.util.ArrayList;
import java.util.List;

@Entity
@Table(name = "shopping_carts")
public class ShoppingCart extends BaseEntity {

    @Convert(converter = BinaryUuidConverter.class)
    @Column(name = "customer_id", nullable = false, unique = true, columnDefinition = "BINARY(16)")
    private java.util.UUID customerId;

    @OneToMany(mappedBy = "cart", cascade = CascadeType.ALL, orphanRemoval = true)
    private List<CartItem> items = new ArrayList<>();

    protected ShoppingCart() {
    }

    public ShoppingCart(java.util.UUID customerId) {
        this.customerId = customerId;
    }

    public java.util.UUID getCustomerId() { return customerId; }
    public List<CartItem> getItems() { return items; }

    public void addOrIncrease(java.util.UUID productId, int quantity) {
        items.stream().filter(item -> item.getProductId().equals(productId)).findFirst()
                .ifPresentOrElse(item -> item.increase(quantity), () -> items.add(new CartItem(this, productId, quantity)));
    }

    public boolean replaceQuantity(java.util.UUID productId, int quantity) {
        return items.stream().filter(item -> item.getProductId().equals(productId)).findFirst()
                .map(item -> {
                    item.replaceQuantity(quantity);
                    return true;
                }).orElse(false);
    }
}
