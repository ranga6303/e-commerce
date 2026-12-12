package com.ramaking.demo.order.internal.service;

import com.ramaking.demo.common.exception.UpstreamException;
import com.ramaking.demo.common.web.CursorPage;
import com.ramaking.demo.common.web.KeysetCursor;
import com.ramaking.demo.integration.razorpay.PaymentGateway;
import com.ramaking.demo.order.api.OrderDto;
import com.ramaking.demo.order.internal.entity.Order;
import com.ramaking.demo.order.internal.entity.Payment;
import com.ramaking.demo.order.internal.repository.OrderRepository;
import com.ramaking.demo.order.internal.repository.PaymentRepository;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;
import java.util.UUID;

@Service
public class OrderService {

    private final CheckoutTransactionService checkoutTransactions;
    private final PaymentGateway paymentGateway;
    private final OrderRepository orderRepository;
    private final PaymentRepository paymentRepository;

    public OrderService(CheckoutTransactionService checkoutTransactions,
                        PaymentGateway paymentGateway,
                        OrderRepository orderRepository,
                        PaymentRepository paymentRepository) {
        this.checkoutTransactions = checkoutTransactions;
        this.paymentGateway = paymentGateway;
        this.orderRepository = orderRepository;
        this.paymentRepository = paymentRepository;
    }

    public OrderDto initiateCheckout(UUID customerId, String idempotencyKey, String shippingAddress) {
        CheckoutTransactionService.PendingCheckout checkout = checkoutTransactions
                .createPending(customerId, idempotencyKey, shippingAddress);
        if (checkout.existing()) {
            return toDto(checkout.order(), checkout.payment());
        }
        try {
            PaymentGateway.GatewayOrder gatewayOrder = paymentGateway
                    .createGatewayOrder(checkout.order().getTotalInPaise(), checkout.order().getId())
                    .get(4, java.util.concurrent.TimeUnit.SECONDS);
            checkoutTransactions.setGatewayOrder(checkout.payment(), gatewayOrder.id());
            return toDto(checkout.order(), checkout.payment());
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            checkoutTransactions.compensate(checkout);
            throw new UpstreamException("Payment provider request failed", ex);
        } catch (ExecutionException | java.util.concurrent.TimeoutException | CompletionException ex) {
            checkoutTransactions.compensate(checkout);
            throw new UpstreamException("Payment provider request failed", ex);
        }
    }

    public CursorPage<OrderDto> findOrders(UUID customerId, String cursor, Integer requestedLimit) {
        int limit = KeysetCursor.limit(requestedLimit, 10, 100);
        var position = KeysetCursor.decode(cursor);
        var orders = position.isPresent()
                ? orderRepository.findForCustomerAfter(customerId, position.get().createdAt(), position.get().id(),
                org.springframework.data.domain.PageRequest.of(0, limit + 1))
                : orderRepository.findForCustomer(customerId, org.springframework.data.domain.PageRequest.of(0, limit + 1));
        var dtos = orders.stream().map(order -> toDto(order,
                paymentRepository.findByOrderId(order.getId()).orElse(null))).toList();
        return KeysetCursor.page(dtos, limit, OrderDto::createdAt, OrderDto::orderId);
    }

    private OrderDto toDto(Order order, Payment payment) {
        return new OrderDto(order.getId(), order.getStatus().name(), payment == null ? null : payment.getRazorpayOrderId(),
                order.getTotalInPaise(), "INR", paymentGateway.keyId(), order.getCreatedAt());
    }
}
