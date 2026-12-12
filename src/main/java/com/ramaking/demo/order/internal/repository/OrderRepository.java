package com.ramaking.demo.order.internal.repository;

import com.ramaking.demo.order.internal.entity.Order;
import com.ramaking.demo.order.internal.entity.OrderStatus;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface OrderRepository extends JpaRepository<Order, UUID> {

    @EntityGraph(attributePaths = "items")
    Optional<Order> findByCustomerIdAndIdempotencyKey(UUID customerId, String idempotencyKey);

    @EntityGraph(attributePaths = "items")
    Optional<Order> findWithItemsById(UUID id);

    @Query("select o from Order o where o.customerId = :customerId "
            + "order by o.createdAt desc, o.id desc")
    List<Order> findForCustomer(@Param("customerId") UUID customerId, Pageable pageable);

    @Query("select o from Order o where o.customerId = :customerId and "
            + "(o.createdAt < :createdAt or (o.createdAt = :createdAt and o.id < :id)) "
            + "order by o.createdAt desc, o.id desc")
    List<Order> findForCustomerAfter(@Param("customerId") UUID customerId,
                                     @Param("createdAt") Instant createdAt,
                                     @Param("id") UUID id,
                                     Pageable pageable);

    @Query(value = "SELECT * FROM orders WHERE status = 'PENDING_PAYMENT' "
            + "AND created_at < (CURRENT_TIMESTAMP(6) - INTERVAL 30 MINUTE) "
            + "ORDER BY created_at, id LIMIT 50 FOR UPDATE SKIP LOCKED", nativeQuery = true)
    List<Order> findExpiredPendingOrders();
}
