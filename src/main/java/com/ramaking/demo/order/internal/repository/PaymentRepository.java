package com.ramaking.demo.order.internal.repository;

import com.ramaking.demo.order.internal.entity.Payment;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Optional;
import java.util.UUID;
import java.util.List;
import org.springframework.data.domain.Pageable;
import com.ramaking.demo.order.internal.entity.PaymentStatus;

public interface PaymentRepository extends JpaRepository<Payment, UUID> {

    Optional<Payment> findByRazorpayOrderId(String razorpayOrderId);

    @Query("select p.order.id from Payment p where p.razorpayOrderId = :razorpayOrderId")
    Optional<UUID> findOrderIdByRazorpayOrderId(@Param("razorpayOrderId") String razorpayOrderId);

    Optional<Payment> findByOrderId(UUID orderId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select p from Payment p where p.order.id = :orderId")
    Optional<Payment> findByOrderIdForUpdate(@Param("orderId") UUID orderId);

    @org.springframework.data.jpa.repository.EntityGraph(attributePaths = "order")
    @Query("select p from Payment p where p.status = :status order by p.gatewayReconciliationDeadline asc")
    List<Payment> findByStatus(@Param("status") PaymentStatus status, Pageable pageable);
}
