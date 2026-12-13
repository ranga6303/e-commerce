package com.ramaking.demo.order.internal.entity;

import com.ramaking.demo.common.persistence.BaseEntity;
import com.ramaking.demo.common.persistence.BinaryUuidConverter;
import jakarta.persistence.Column;
import jakarta.persistence.Convert;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;

import java.util.UUID;

@Entity
@Table(name = "order_items")
public class OrderItem extends BaseEntity {

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "order_id", nullable = false)
    private Order order;

    @Convert(converter = BinaryUuidConverter.class)
    @Column(name = "product_id", nullable = false, columnDefinition = "BINARY(16)")
    private UUID productId;

    @Column(name = "product_title_snapshot", nullable = false, length = 200)
    private String productTitleSnapshot;

    @Column(nullable = false)
    private int quantity;

    @Column(name = "price_at_purchase_in_paise", nullable = false)
    private long priceAtPurchaseInPaise;

    @Convert(converter = BinaryUuidConverter.class)
    @Column(name = "cart_item_id", columnDefinition = "BINARY(16)")
    private UUID cartItemId;

    @Column(name = "cart_item_version")
    private Long cartItemVersion;

    protected OrderItem() {
    }

    public OrderItem(Order order, UUID productId, String productTitleSnapshot, int quantity, long priceAtPurchaseInPaise) {
        this(order, productId, productTitleSnapshot, quantity, priceAtPurchaseInPaise, null, null);
    }

    public OrderItem(Order order, UUID productId, String productTitleSnapshot, int quantity, long priceAtPurchaseInPaise,
                     UUID cartItemId, Long cartItemVersion) {
        this.order = order;
        this.productId = productId;
        this.productTitleSnapshot = productTitleSnapshot;
        this.quantity = quantity;
        this.priceAtPurchaseInPaise = priceAtPurchaseInPaise;
        this.cartItemId = cartItemId;
        this.cartItemVersion = cartItemVersion;
    }

    public Order getOrder() { return order; }
    public UUID getProductId() { return productId; }
    public String getProductTitleSnapshot() { return productTitleSnapshot; }
    public int getQuantity() { return quantity; }
    public long getPriceAtPurchaseInPaise() { return priceAtPurchaseInPaise; }
    public UUID getCartItemId() { return cartItemId; }
    public Long getCartItemVersion() { return cartItemVersion; }
}
