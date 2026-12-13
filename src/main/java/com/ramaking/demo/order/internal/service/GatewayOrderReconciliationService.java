package com.ramaking.demo.order.internal.service;

import com.ramaking.demo.catalog.api.StockService;
import com.ramaking.demo.integration.razorpay.PaymentGateway;
import com.ramaking.demo.integration.razorpay.RazorpayProperties;
import com.ramaking.demo.order.internal.entity.Order;
import com.ramaking.demo.order.internal.entity.OrderItem;
import com.ramaking.demo.order.internal.entity.OrderStatus;
import com.ramaking.demo.order.internal.entity.Payment;
import com.ramaking.demo.order.internal.entity.PaymentStatus;
import com.ramaking.demo.order.internal.repository.OrderRepository;
import com.ramaking.demo.order.internal.repository.PaymentRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.PageRequest;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

@Service
public class GatewayOrderReconciliationService {

    private static final Logger log = LoggerFactory.getLogger(GatewayOrderReconciliationService.class);

    private final PaymentRepository paymentRepository;
    private final PaymentGateway paymentGateway;
    private final CheckoutTransactionService checkoutTransactions;
    private final OrderRepository orderRepository;
    private final StockService stockService;

    public GatewayOrderReconciliationService(PaymentRepository paymentRepository,
                                             PaymentGateway paymentGateway,
                                             CheckoutTransactionService checkoutTransactions,
                                             OrderRepository orderRepository,
                                             StockService stockService) {
        this.paymentRepository = paymentRepository;
        this.paymentGateway = paymentGateway;
        this.checkoutTransactions = checkoutTransactions;
        this.orderRepository = orderRepository;
        this.stockService = stockService;
    }

    @Scheduled(
            initialDelayString = "${app.scheduling.initial-delay:0}",
            fixedDelayString = "${app.scheduling.gateway-reconciliation-delay:60000}")
    public void reconcileBatch() {
        for (Payment payment : paymentRepository.findByStatus(
                PaymentStatus.GATEWAY_ORDER_PENDING, PageRequest.of(0, 50))) {
            try {
                checkoutTransactions.promoteExpiredGatewayOperation(payment.getOrder().getId());
            } catch (RuntimeException ex) {
                log.error("Expired gateway operation promotion failed; continuing batch paymentId={}",
                        payment.getId(), ex);
            }
        }
        for (Payment payment : paymentRepository.findByStatus(
                PaymentStatus.GATEWAY_ORDER_REQUIRES_RECONCILIATION, PageRequest.of(0, 50))) {
            try {
                reconcile(payment.getId());
            } catch (RuntimeException ex) {
                log.error("Gateway order reconciliation failed; continuing batch paymentId={}",
                        payment.getId(), ex);
            }
        }
    }

    public void reconcile(UUID paymentId) {
        Payment payment = paymentRepository.findById(paymentId).orElse(null);
        if (payment == null || payment.getStatus() != PaymentStatus.GATEWAY_ORDER_REQUIRES_RECONCILIATION) {
            return;
        }
        try {
            PaymentGateway.GatewayOrderLookup lookup = paymentGateway
                    .findGatewayOrderByReceipt(payment.getGatewayReceipt()).join();
            if (lookup.order().isPresent()) {
                PaymentGateway.GatewayOrder order = lookup.order().get();
                if (order.amountInPaise() != payment.getAmountInPaise()) {
                    throw new IllegalStateException("Gateway order amount does not match payment");
                }
                if (!"INR".equals(order.currency())) {
                    throw new IllegalStateException("Gateway order currency does not match payment currency");
                }
                checkoutTransactions.resolveGatewayOrder(payment.getOrder().getId(), order.id());
            } else if (lookup.authoritativeAbsence()) {
                expireIfStillUnresolved(payment.getOrder().getId());
            } else if (payment.getGatewayReconciliationDeadline() != null
                    && payment.getGatewayReconciliationDeadline().isBefore(Instant.now())) {
                checkoutTransactions.markGatewayOrderManualReview(payment.getOrder().getId());
                log.warn("Gateway list lookup was inconclusive after deadline; manual review required paymentId={}",
                        paymentId);
            }
        } catch (PaymentGateway.GatewayLookupUnavailableException | java.util.concurrent.CompletionException ex) {
            if (payment.getGatewayReconciliationDeadline() != null
                    && payment.getGatewayReconciliationDeadline().isBefore(Instant.now())) {
                checkoutTransactions.markGatewayOrderManualReview(payment.getOrder().getId());
            }
            log.warn("Gateway order outcome remains unresolved; manual reconciliation may be required paymentId={}",
                    paymentId, ex);
        }
    }

    @Transactional
    public void expireIfStillUnresolved(UUID orderId) {
        Order order = orderRepository.findByIdForUpdate(orderId).orElse(null);
        if (order == null || order.getStatus() != OrderStatus.PENDING_PAYMENT) {
            return;
        }
        Payment payment = paymentRepository.findByOrderIdForUpdate(orderId).orElse(null);
        if (payment == null || payment.getStatus() != PaymentStatus.GATEWAY_ORDER_REQUIRES_RECONCILIATION) {
            return;
        }
        if (payment.getGatewayReconciliationDeadline() != null
                && payment.getGatewayReconciliationDeadline().isAfter(Instant.now())) {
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
