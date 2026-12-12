package com.ramaking.demo.cart.internal.repository;

import com.ramaking.demo.cart.internal.entity.CartItem;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.UUID;

public interface CartItemRepository extends JpaRepository<CartItem, UUID> {
}
