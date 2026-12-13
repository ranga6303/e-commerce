package com.ramaking.demo.order.internal.service;

import com.ramaking.demo.common.exception.UpstreamException;
import com.ramaking.demo.common.web.CursorPage;
import com.ramaking.demo.common.web.KeysetCursor;
import com.ramaking.demo.integration.razorpay.PaymentGateway;
import com.ramaking.demo.integration.razorpay.RazorpayProperties;
import com.ramaking.demo.order.api.OrderDto;
import com.ramaking.demo.order.internal.entity.Order;
import com.ramaking.demo.order.internal.entity.Payment;
import com.ramaking.demo.order.internal.repository.OrderRepository;
import com.ramaking.demo.order.internal.repository.PaymentRepository;
import org.springframework.stereotype.Service;
import org.springframework.dao.DataIntegrityViolationException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.UUID;

@Service
public class OrderService {

    private static final Logger log = LoggerFactory.getLogger(OrderService.class);

    private final CheckoutTransactionService checkoutTransactions;
    private final PaymentGateway paymentGateway;
    private final OrderRepository orderRepository;
    private final PaymentRepository paymentRepository;
    private final RazorpayProperties razorpayProperties;

    public OrderService(CheckoutTransactionService checkoutTransactions,
                        PaymentGateway paymentGateway,
                        OrderRepository orderRepository,
                        PaymentRepository paymentRepository,
                        RazorpayProperties razorpayProperties) {
        this.checkoutTransactions = checkoutTransactions;
        this.paymentGateway = paymentGateway;
        this.orderRepository = orderRepository;
        this.paymentRepository = paymentRepository;
        this.razorpayProperties = razorpayProperties;
    }

    public OrderDto initiateCheckout(UUID customerId, String idempotencyKey, String shippingAddress) {
        CheckoutTransactionService.PendingCheckout checkout;
        try {
            checkout = checkoutTransactions.createPending(customerId, idempotencyKey, shippingAddress);
        } catch (DataIntegrityViolationException race) {
            // A concurrent request may have won the database unique key race after both
            // transactions observed no existing order. Re-read the authoritative row.
            checkout = orderRepository.findByCustomerIdAndIdempotencyKey(customerId, idempotencyKey)
                    .map(order -> new CheckoutTransactionService.PendingCheckout(order,
                            paymentRepository.findByOrderId(order.getId()).orElse(null), true, java.util.Map.of()))
                    .orElseThrow(() -> race);
        }
        if (checkout.existing()) {
            if (checkout.payment() != null
                    && checkout.payment().getStatus() == com.ramaking.demo.order.internal.entity.PaymentStatus.COMPENSATION_REQUIRES_RECONCILIATION) {
                checkoutTransactions.recoverCompensation(checkout.order().getId());
                Order recoveredOrder = orderRepository.findById(checkout.order().getId()).orElse(checkout.order());
                return toDto(recoveredOrder, paymentRepository.findByOrderId(checkout.order().getId()).orElse(null));
            }
            return toDto(checkout.order(), checkout.payment());
        }
        String receipt = checkout.order().getId().toString();
        checkoutTransactions.beginGatewayOrderCreation(checkout.order().getId(), receipt, Instant.now(),
                Instant.now().plus(razorpayProperties.getReconciliationWindow()));
        CompletableFuture<PaymentGateway.GatewayOrder> gatewayFuture = null;
        try {
            gatewayFuture = paymentGateway.createGatewayOrder(checkout.order().getTotalInPaise(), checkout.order().getId());
            PaymentGateway.GatewayOrder gatewayOrder = gatewayFuture.get(
                    razorpayProperties.effectiveCheckoutDeadline().toMillis(), TimeUnit.MILLISECONDS);
            if (gatewayOrder.amountInPaise() != checkout.order().getTotalInPaise()
                    || !"INR".equals(gatewayOrder.currency())) {
                throw new PaymentGateway.GatewayRejectedException(
                        "Gateway order amount or currency does not match checkout");
            }
            checkoutTransactions.setGatewayOrder(checkout.order().getId(), gatewayOrder.id());
            checkout.payment().resolveGatewayOrder(gatewayOrder.id());
            return toDto(checkout.order(), checkout.payment());
        } catch (PaymentGateway.GatewayRejectedException ex) {
            compensateOrRecordFailure(checkout);
            throw new UpstreamException("Payment provider rejected checkout", ex);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            cancelGatewayFuture(gatewayFuture, checkout.order().getId(), ex);
            if (isAmbiguous(ex)) {
                checkoutTransactions.markGatewayOrderAmbiguous(checkout.order().getId());
            } else {
                compensateOrRecordFailure(checkout);
            }
            throw new UpstreamException("Payment provider request failed", ex);
        } catch (ExecutionException | java.util.concurrent.TimeoutException | CompletionException
                 | CancellationException ex) {
            cancelGatewayFuture(gatewayFuture, checkout.order().getId(), ex);
            if (isAmbiguous(ex)) {
                checkoutTransactions.markGatewayOrderAmbiguous(checkout.order().getId());
            } else {
                compensateOrRecordFailure(checkout);
            }
            throw new UpstreamException("Payment provider request failed", ex);
        }
    }

    private void compensateOrRecordFailure(CheckoutTransactionService.PendingCheckout checkout) {
        try {
            checkoutTransactions.compensate(checkout);
        } catch (RuntimeException compensationFailure) {
            try {
                checkoutTransactions.markCompensationRequired(checkout.order().getId());
            } catch (RuntimeException stateFailure) {
                compensationFailure.addSuppressed(stateFailure);
            }
            throw new UpstreamException("Checkout compensation requires recovery", compensationFailure);
        }
    }

    private boolean isAmbiguous(Throwable failure) {
        Throwable current = failure;
        while (current != null) {
            if (current instanceof PaymentGateway.GatewayAmbiguousException
                    || current instanceof java.util.concurrent.TimeoutException
                    || current instanceof java.io.IOException) {
                return true;
            }
            if (current instanceof PaymentGateway.GatewayRejectedException) {
                return false;
            }
            current = current.getCause();
        }
        return true;
    }

    private void cancelGatewayFuture(CompletableFuture<?> gatewayFuture, UUID orderId, Throwable failure) {
        if (gatewayFuture != null && !gatewayFuture.isDone()) {
            boolean cancelled = gatewayFuture.cancel(true);
            log.warn("Gateway checkout future cancelled after failure orderId={} cancelled={} cause={}",
                    orderId, cancelled, failure.toString());
        } else {
            log.warn("Gateway checkout failed orderId={} cause={}", orderId, failure.toString());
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
