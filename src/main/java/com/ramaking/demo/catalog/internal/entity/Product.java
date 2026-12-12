package com.ramaking.demo.catalog.internal.entity;

import com.ramaking.demo.common.persistence.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

@Entity
@Table(name = "products")
public class Product extends BaseEntity {

    @Column(nullable = false)
    private String title;

    private String description;

    @Column(name = "price_in_paise", nullable = false)
    private long priceInPaise;

    @Column(name = "stock_quantity", nullable = false)
    private int stockQuantity;

    @Column(name = "is_active", nullable = false)
    private boolean active;

    protected Product() {
    }

    public Product(String title, String description, long priceInPaise, int stockQuantity, boolean active) {
        this.title = title;
        this.description = description;
        this.priceInPaise = priceInPaise;
        this.stockQuantity = stockQuantity;
        this.active = active;
    }

    public String getTitle() { return title; }
    public String getDescription() { return description; }
    public long getPriceInPaise() { return priceInPaise; }
    public int getStockQuantity() { return stockQuantity; }
    public boolean isActive() { return active; }
}
