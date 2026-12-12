package com.ramaking.demo.order.internal.entity;

import com.ramaking.demo.common.exception.ConflictException;
import com.ramaking.demo.common.persistence.BaseEntity;
import com.ramaking.demo.common.persistence.BinaryUuidConverter;
import jakarta.persistence.CascadeType;
import jakarta.persistence.Column;
import jakarta.persistence.Convert;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.OneToMany;
import jakarta.persistence.Table;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

@Entity
@Table(name = "orders")
public class Order extends BaseEntity {

    @Convert(converter = BinaryUuidConverter.class)
    @Column(name = "customer_id", nullable = false, columnDefinition = "BINARY(16)")
    private UUID customerId;

    @Column(name = "total_in_paise", nullable = false)
    private long totalInPaise;

    @Column(name = "shipping_address_snapshot", nullable = false, columnDefinition = "TEXT")
    private String shippingAddressSnapshot;

    @Column(name = "idempotency_key", nullable = false, length = 100)
    private String idempotencyKey;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 30)
    private OrderStatus status;

    @OneToMany(mappedBy = "order", cascade = CascadeType.ALL, orphanRemoval = true)
    private List<OrderItem> items = new ArrayList<>();

    protected Order() {
    }

    public Order(UUID customerId, long totalInPaise, String shippingAddressSnapshot, String idempotencyKey) {
        this.customerId = customerId;
        this.totalInPaise = totalInPaise;
        this.shippingAddressSnapshot = shippingAddressSnapshot;
        this.idempotencyKey = idempotencyKey;
        this.status = OrderStatus.PENDING_PAYMENT;
    }

    public UUID getCustomerId() { return customerId; }
    public long getTotalInPaise() { return totalInPaise; }
    public String getShippingAddressSnapshot() { return shippingAddressSnapshot; }
    public String getIdempotencyKey() { return idempotencyKey; }
    public OrderStatus getStatus() { return status; }
    public List<OrderItem> getItems() { return items; }

    public void addItem(OrderItem item) { items.add(item); }

    public void markPaid() {
        require(OrderStatus.PENDING_PAYMENT, "Only pending orders can be paid");
        status = OrderStatus.PAID;
    }

    public void cancel() {
        require(OrderStatus.PENDING_PAYMENT, "Only pending orders can be cancelled");
        status = OrderStatus.CANCELLED;
    }

    public void markShipped() {
        require(OrderStatus.PAID, "Only paid orders can be shipped");
        status = OrderStatus.SHIPPED;
    }

    public void markDelivered() {
        require(OrderStatus.SHIPPED, "Only shipped orders can be delivered");
        status = OrderStatus.DELIVERED;
    }

    private void require(OrderStatus expected, String message) {
        if (status != expected) {
            throw new ConflictException("INVALID_ORDER_STATE", message);
        }
    }
}
