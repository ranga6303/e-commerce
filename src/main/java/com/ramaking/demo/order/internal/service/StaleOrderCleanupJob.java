package com.ramaking.demo.order.internal.service;

import com.ramaking.demo.catalog.api.StockService;
import com.ramaking.demo.order.internal.entity.Order;
import com.ramaking.demo.order.internal.entity.OrderItem;
import com.ramaking.demo.order.internal.repository.OrderRepository;
import com.ramaking.demo.order.internal.repository.PaymentRepository;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

@Component
public class StaleOrderCleanupJob {

    private final OrderRepository orderRepository;
    private final PaymentRepository paymentRepository;
    private final StockService stockService;

    public StaleOrderCleanupJob(OrderRepository orderRepository, PaymentRepository paymentRepository,
                                StockService stockService) {
        this.orderRepository = orderRepository;
        this.paymentRepository = paymentRepository;
        this.stockService = stockService;
    }

    @Scheduled(fixedDelay = 300_000)
    @Transactional
    public void cancelExpiredOrders() {
        for (Order order : orderRepository.findExpiredPendingOrders()) {
            order.cancel();
            paymentRepository.findByOrderId(order.getId()).ifPresent(payment -> payment.markFailed(null));
            stockService.releaseStock(quantities(order));
            orderRepository.save(order);
        }
    }

    private static Map<UUID, Integer> quantities(Order order) {
        Map<UUID, Integer> quantities = new LinkedHashMap<>();
        for (OrderItem item : order.getItems()) {
            quantities.merge(item.getProductId(), item.getQuantity(), Integer::sum);
        }
        return quantities;
    }
}
