package com.ramaking.demo.order.internal.service;

import com.ramaking.demo.catalog.api.StockService;
import com.ramaking.demo.order.internal.entity.Order;
import com.ramaking.demo.order.internal.entity.OrderItem;
import com.ramaking.demo.order.internal.repository.OrderRepository;
import com.ramaking.demo.order.internal.repository.PaymentRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

@Service
public class StaleOrderCancellationService {

    private final OrderRepository orderRepository;
    private final PaymentRepository paymentRepository;
    private final StockService stockService;

    public StaleOrderCancellationService(OrderRepository orderRepository,
                                         PaymentRepository paymentRepository,
                                         StockService stockService) {
        this.orderRepository = orderRepository;
        this.paymentRepository = paymentRepository;
        this.stockService = stockService;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void cancelIfPending(UUID orderId) {
        Order order = orderRepository.findByIdForUpdate(orderId).orElse(null);
        if (order == null || order.getStatus() != com.ramaking.demo.order.internal.entity.OrderStatus.PENDING_PAYMENT) {
            return;
        }

        var payment = paymentRepository.findByOrderIdForUpdate(orderId).orElse(null);
        if (payment == null || payment.getStatus() != com.ramaking.demo.order.internal.entity.PaymentStatus.CREATED) {
            return;
        }

        order.cancel();
        payment.markFailed(null);
        stockService.releaseStock(quantities(order));
        orderRepository.save(order);
        paymentRepository.save(payment);
    }

    private static Map<UUID, Integer> quantities(Order order) {
        Map<UUID, Integer> quantities = new LinkedHashMap<>();
        for (OrderItem item : order.getItems()) {
            quantities.merge(item.getProductId(), item.getQuantity(), Integer::sum);
        }
        return quantities;
    }
}
