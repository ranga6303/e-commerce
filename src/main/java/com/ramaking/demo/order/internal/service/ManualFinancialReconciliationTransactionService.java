package com.ramaking.demo.order.internal.service;

import com.ramaking.demo.common.exception.ConflictException;
import com.ramaking.demo.order.internal.entity.FinancialReconciliationAudit;
import com.ramaking.demo.order.internal.entity.PaymentStatus;
import com.ramaking.demo.order.internal.repository.FinancialReconciliationAuditRepository;
import com.ramaking.demo.order.internal.repository.OrderRepository;
import com.ramaking.demo.order.internal.repository.PaymentRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;

@Service
public class ManualFinancialReconciliationTransactionService {

    private final OrderRepository orderRepository;
    private final PaymentRepository paymentRepository;
    private final FinancialReconciliationAuditRepository auditRepository;

    public ManualFinancialReconciliationTransactionService(OrderRepository orderRepository,
                                                           PaymentRepository paymentRepository,
                                                           FinancialReconciliationAuditRepository auditRepository) {
        this.orderRepository = orderRepository;
        this.paymentRepository = paymentRepository;
        this.auditRepository = auditRepository;
    }

    @Transactional
    public FinancialReconciliationAudit attachVerifiedGatewayOrder(UUID paymentId, String gatewayOrderId,
                                                                    String operatorId, String reason,
                                                                    String idempotencyKey) {
        var existing = auditRepository.findByPaymentIdAndIdempotencyKey(paymentId, idempotencyKey);
        if (existing.isPresent()) {
            return existing.get();
        }
        var paymentReference = paymentRepository.findById(paymentId).orElseThrow();
        var order = orderRepository.findByIdForUpdate(paymentReference.getOrder().getId()).orElseThrow();
        var payment = paymentRepository.findByOrderIdForUpdate(order.getId()).orElseThrow();
        PaymentStatus previous = payment.getStatus();
        if (previous != PaymentStatus.GATEWAY_ORDER_REQUIRES_RECONCILIATION
                && previous != PaymentStatus.GATEWAY_ORDER_MANUAL_REVIEW) {
            throw new ConflictException("INVALID_RECONCILIATION_STATE",
                    "Only unresolved gateway orders can be reconciled");
        }
        if (order.getStatus() != com.ramaking.demo.order.internal.entity.OrderStatus.PENDING_PAYMENT) {
            throw new ConflictException("INVALID_RECONCILIATION_STATE",
                    "The order is no longer pending payment");
        }
        payment.resolveGatewayOrder(gatewayOrderId);
        paymentRepository.save(payment);
        return auditRepository.save(new FinancialReconciliationAudit(payment, idempotencyKey, operatorId,
                reason, "ATTACH_VERIFIED_GATEWAY_ORDER", previous, payment.getStatus(), gatewayOrderId));
    }
}
