package com.ramaking.demo.order.internal.service;

import com.ramaking.demo.order.internal.entity.Order;
import com.ramaking.demo.order.internal.entity.OrderStatus;
import com.ramaking.demo.order.internal.repository.OrderRepository;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import org.springframework.data.domain.PageRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Instant;

@Component
public class StaleOrderCleanupJob {

    private static final Logger log = LoggerFactory.getLogger(StaleOrderCleanupJob.class);

    private final OrderRepository orderRepository;
    private final StaleOrderCancellationService cancellationService;

    public StaleOrderCleanupJob(OrderRepository orderRepository,
                                StaleOrderCancellationService cancellationService) {
        this.orderRepository = orderRepository;
        this.cancellationService = cancellationService;
    }

    @Scheduled(
            initialDelayString = "${app.scheduling.initial-delay:0}",
            fixedDelayString = "${app.scheduling.stale-order-cleanup-delay:300000}")
    public void cancelExpiredOrders() {
        for (Order order : orderRepository.findExpiredPendingOrders(
                OrderStatus.PENDING_PAYMENT, Instant.now().minusSeconds(30 * 60), PageRequest.of(0, 50))) {
            try {
                cancellationService.cancelIfPending(order.getId());
            } catch (RuntimeException ex) {
                log.error("Stale order cancellation failed; continuing cleanup batch orderId={}",
                        order.getId(), ex);
            }
        }
    }
}
