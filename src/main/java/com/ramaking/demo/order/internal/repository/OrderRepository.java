package com.ramaking.demo.order.internal.repository;

import com.ramaking.demo.order.internal.entity.Order;
import com.ramaking.demo.order.internal.entity.OrderStatus;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import jakarta.persistence.LockModeType;

public interface OrderRepository extends JpaRepository<Order, UUID> {

    @EntityGraph(attributePaths = "items")
    Optional<Order> findByCustomerIdAndIdempotencyKey(UUID customerId, String idempotencyKey);

    @EntityGraph(attributePaths = "items")
    Optional<Order> findWithItemsById(UUID id);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @EntityGraph(attributePaths = "items")
    @Query("select o from Order o where o.id = :id")
    Optional<Order> findByIdForUpdate(@Param("id") UUID id);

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

    @Query("select o from Order o where o.status = :status and "
            + "o.createdAt < :cutoff order by o.createdAt asc, o.id asc")
    List<Order> findExpiredPendingOrders(@Param("status") OrderStatus status,
                                         @Param("cutoff") Instant cutoff,
                                         Pageable pageable);
}
