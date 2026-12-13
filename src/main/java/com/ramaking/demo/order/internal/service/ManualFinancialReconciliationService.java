package com.ramaking.demo.order.internal.service;

import com.ramaking.demo.common.exception.BadRequestException;
import com.ramaking.demo.integration.razorpay.PaymentGateway;
import com.ramaking.demo.order.internal.entity.FinancialReconciliationAudit;
import com.ramaking.demo.order.internal.repository.PaymentRepository;
import org.springframework.stereotype.Service;

import java.util.UUID;

@Service
public class ManualFinancialReconciliationService {

    private final PaymentRepository paymentRepository;
    private final PaymentGateway paymentGateway;
    private final ManualFinancialReconciliationTransactionService transactionService;

    public ManualFinancialReconciliationService(PaymentRepository paymentRepository,
                                                PaymentGateway paymentGateway,
                                                ManualFinancialReconciliationTransactionService transactionService) {
        this.paymentRepository = paymentRepository;
        this.paymentGateway = paymentGateway;
        this.transactionService = transactionService;
    }

    public FinancialReconciliationAudit attachVerifiedGatewayOrder(UUID paymentId, String operatorId,
                                                                    String reason, String idempotencyKey) {
        if (operatorId == null || operatorId.isBlank() || reason == null || reason.isBlank()
                || idempotencyKey == null || idempotencyKey.isBlank()) {
            throw new BadRequestException("INVALID_RECONCILIATION_REQUEST",
                    "Operator identity, reason, and idempotency key are required");
        }
        var payment = paymentRepository.findById(paymentId).orElseThrow();
        if (payment.getGatewayReceipt() == null || payment.getGatewayReceipt().isBlank()) {
            throw new BadRequestException("MISSING_GATEWAY_EVIDENCE", "Payment has no gateway receipt");
        }
        PaymentGateway.GatewayOrderLookup lookup = paymentGateway
                .findGatewayOrderByReceipt(payment.getGatewayReceipt()).join();
        var gatewayOrder = lookup.order().orElseThrow(() -> new BadRequestException(
                "GATEWAY_EVIDENCE_NOT_FOUND", "Gateway evidence was not found"));
        if (gatewayOrder.amountInPaise() != payment.getAmountInPaise()
                || !"INR".equals(gatewayOrder.currency())) {
            throw new BadRequestException("GATEWAY_EVIDENCE_MISMATCH",
                    "Gateway evidence does not match the payment");
        }
        return transactionService.attachVerifiedGatewayOrder(paymentId, gatewayOrder.id(), operatorId,
                reason, idempotencyKey);
    }
}
