package com.ramaking.demo.order.internal.service;

import com.ramaking.demo.order.internal.entity.PaymentStatus;
import com.ramaking.demo.order.internal.repository.PaymentRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.PageRequest;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
public class CompensationRecoveryJob {

    private static final Logger log = LoggerFactory.getLogger(CompensationRecoveryJob.class);

    private final PaymentRepository paymentRepository;
    private final CheckoutTransactionService checkoutTransactions;

    public CompensationRecoveryJob(PaymentRepository paymentRepository,
                                   CheckoutTransactionService checkoutTransactions) {
        this.paymentRepository = paymentRepository;
        this.checkoutTransactions = checkoutTransactions;
    }

    @Scheduled(
            initialDelayString = "${app.scheduling.initial-delay:0}",
            fixedDelayString = "${app.scheduling.compensation-recovery-delay:60000}")
    public void recoverBatch() {
        for (var payment : paymentRepository.findByStatus(
                PaymentStatus.COMPENSATION_REQUIRES_RECONCILIATION, PageRequest.of(0, 50))) {
            try {
                checkoutTransactions.recoverCompensation(payment.getOrder().getId());
            } catch (RuntimeException ex) {
                log.error("Compensation recovery failed; continuing batch paymentId={}", payment.getId(), ex);
            }
        }
    }
}
