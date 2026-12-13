package com.ramaking.demo.order.internal.repository;

import com.ramaking.demo.order.internal.entity.FinancialReconciliationAudit;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;
import java.util.UUID;

public interface FinancialReconciliationAuditRepository extends JpaRepository<FinancialReconciliationAudit, UUID> {
    Optional<FinancialReconciliationAudit> findByPaymentIdAndIdempotencyKey(UUID paymentId, String idempotencyKey);
}
