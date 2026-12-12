package com.ramaking.demo.catalog.internal.repository;

import com.ramaking.demo.catalog.internal.entity.Product;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public interface ProductRepository extends JpaRepository<Product, UUID> {

    @Query("select p from Product p where p.active = true order by p.createdAt desc, p.id desc")
    List<Product> findActive(Pageable pageable);

    @Query("select p from Product p where p.active = true and "
            + "(p.createdAt < :createdAt or (p.createdAt = :createdAt and p.id < :id)) "
            + "order by p.createdAt desc, p.id desc")
    List<Product> findActiveAfter(@Param("createdAt") Instant createdAt,
                                  @Param("id") UUID id,
                                  Pageable pageable);

    @Query("select p from Product p where p.active = true and p.id = :id")
    java.util.Optional<Product> findActiveById(@Param("id") UUID id);

    @Modifying
    @Query(value = "UPDATE products SET stock_quantity = stock_quantity - :quantity "
            + "WHERE id = :id AND is_active = TRUE AND stock_quantity >= :quantity", nativeQuery = true)
    int reserveStock(@Param("id") UUID id, @Param("quantity") int quantity);

    @Modifying
    @Query(value = "UPDATE products SET stock_quantity = stock_quantity + :quantity WHERE id = :id", nativeQuery = true)
    int releaseStock(@Param("id") UUID id, @Param("quantity") int quantity);
}
