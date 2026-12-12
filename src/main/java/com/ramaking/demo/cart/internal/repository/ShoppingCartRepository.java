package com.ramaking.demo.cart.internal.repository;

import com.ramaking.demo.cart.internal.entity.ShoppingCart;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;
import java.util.UUID;

public interface ShoppingCartRepository extends JpaRepository<ShoppingCart, UUID> {

    @EntityGraph(attributePaths = "items")
    Optional<ShoppingCart> findByCustomerId(UUID customerId);
}
