package com.ramaking.demo.order.internal.service;

import com.ramaking.demo.cart.api.CartCheckoutItem;
import com.ramaking.demo.cart.api.CartService;
import com.ramaking.demo.catalog.api.ProductCatalogService;
import com.ramaking.demo.catalog.api.ProductSnapshot;
import com.ramaking.demo.catalog.api.StockService;
import com.ramaking.demo.common.exception.BadRequestException;
import com.ramaking.demo.common.exception.ResourceNotFoundException;
import com.ramaking.demo.order.internal.entity.Order;
import com.ramaking.demo.order.internal.entity.OrderItem;
import com.ramaking.demo.order.internal.entity.Payment;
import com.ramaking.demo.order.internal.repository.OrderRepository;
import com.ramaking.demo.order.internal.repository.PaymentRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.time.Instant;
import java.util.stream.Collectors;

@Service
public class CheckoutTransactionService {

    private final OrderRepository orderRepository;
    private final PaymentRepository paymentRepository;
    private final CartService cartService;
    private final ProductCatalogService productCatalogService;
    private final StockService stockService;

    public CheckoutTransactionService(OrderRepository orderRepository,
                                      PaymentRepository paymentRepository,
                                      CartService cartService,
                                      ProductCatalogService productCatalogService,
                                      StockService stockService) {
        this.orderRepository = orderRepository;
        this.paymentRepository = paymentRepository;
        this.cartService = cartService;
        this.productCatalogService = productCatalogService;
        this.stockService = stockService;
    }

    @Transactional
    public PendingCheckout createPending(UUID customerId, String idempotencyKey, String shippingAddress) {
        var existing = orderRepository.findByCustomerIdAndIdempotencyKey(customerId, idempotencyKey);
        if (existing.isPresent()) {
            Payment payment = paymentRepository.findByOrderId(existing.get().getId()).orElse(null);
            return new PendingCheckout(existing.get(), payment, true, Map.of());
        }

        var checkoutSnapshot = cartService.checkoutSnapshot(customerId);
        if (checkoutSnapshot.items().isEmpty()) {
            throw new BadRequestException("EMPTY_CART", "Cart must contain at least one item");
        }
        Map<UUID, ProductSnapshot> products = productCatalogService.getProductSnapshots(
                checkoutSnapshot.items().stream().map(CartCheckoutItem::productId).collect(Collectors.toSet()));
        if (products.size() != checkoutSnapshot.items().size()) {
            throw new ResourceNotFoundException("One or more products are not active");
        }
        Map<UUID, Integer> quantities = new LinkedHashMap<>();
        long total = 0L;
        for (CartCheckoutItem item : checkoutSnapshot.items()) {
            ProductSnapshot product = products.get(item.productId());
            total = Math.addExact(total, Math.multiplyExact(product.priceInPaise(), item.quantity()));
            quantities.merge(item.productId(), item.quantity(), Integer::sum);
        }
        stockService.reserveStock(quantities);
        Order order = new Order(customerId, total, shippingAddress, idempotencyKey);
        for (CartCheckoutItem item : checkoutSnapshot.items()) {
            ProductSnapshot product = products.get(item.productId());
            order.addItem(new OrderItem(order, product.id(), product.title(), item.quantity(), product.priceInPaise(),
                    item.cartItemId(), item.cartItemVersion()));
        }
        orderRepository.save(order);
        Payment payment = paymentRepository.save(new Payment(order, total));
        return new PendingCheckout(order, payment, false, quantities);
    }

    @Transactional
    public void beginGatewayOrderCreation(UUID orderId, String receipt, Instant startedAt, Instant deadline) {
        Order order = orderRepository.findByIdForUpdate(orderId).orElseThrow();
        Payment payment = paymentRepository.findByOrderIdForUpdate(order.getId()).orElseThrow();
        if (order.getStatus() == com.ramaking.demo.order.internal.entity.OrderStatus.PENDING_PAYMENT
                && payment.getStatus() == com.ramaking.demo.order.internal.entity.PaymentStatus.CREATED) {
            payment.beginGatewayOrderCreation(receipt, startedAt, deadline);
            paymentRepository.save(payment);
        }
    }

    @Transactional
    public void setGatewayOrder(UUID orderId, String gatewayOrderId) {
        Order order = orderRepository.findByIdForUpdate(orderId).orElseThrow();
        Payment payment = paymentRepository.findByOrderIdForUpdate(order.getId()).orElseThrow();
        if (order.getStatus() != com.ramaking.demo.order.internal.entity.OrderStatus.PENDING_PAYMENT
                || (payment.getStatus() != com.ramaking.demo.order.internal.entity.PaymentStatus.GATEWAY_ORDER_PENDING
                && payment.getStatus() != com.ramaking.demo.order.internal.entity.PaymentStatus.GATEWAY_ORDER_REQUIRES_RECONCILIATION)) {
            return;
        }
        payment.resolveGatewayOrder(gatewayOrderId);
        paymentRepository.save(payment);
    }

    @Transactional
    public void markGatewayOrderAmbiguous(UUID orderId) {
        Order order = orderRepository.findByIdForUpdate(orderId).orElseThrow();
        Payment payment = paymentRepository.findByOrderIdForUpdate(order.getId()).orElseThrow();
        if (payment.getStatus() == com.ramaking.demo.order.internal.entity.PaymentStatus.GATEWAY_ORDER_PENDING) {
            payment.markGatewayOrderAmbiguous();
            paymentRepository.save(payment);
        }
    }

    @Transactional
    public void markGatewayOrderManualReview(UUID orderId) {
        Order order = orderRepository.findByIdForUpdate(orderId).orElseThrow();
        Payment payment = paymentRepository.findByOrderIdForUpdate(order.getId()).orElseThrow();
        if (payment.getStatus() == com.ramaking.demo.order.internal.entity.PaymentStatus.GATEWAY_ORDER_REQUIRES_RECONCILIATION) {
            payment.markGatewayOrderManualReview();
            paymentRepository.save(payment);
        }
    }

    @Transactional
    public void promoteExpiredGatewayOperation(UUID orderId) {
        Order order = orderRepository.findByIdForUpdate(orderId).orElseThrow();
        Payment payment = paymentRepository.findByOrderIdForUpdate(order.getId()).orElseThrow();
        if (payment.getStatus() == com.ramaking.demo.order.internal.entity.PaymentStatus.GATEWAY_ORDER_PENDING
                && payment.getGatewayReconciliationDeadline() != null
                && payment.getGatewayReconciliationDeadline().isBefore(Instant.now())) {
            payment.markGatewayOrderAmbiguous();
            paymentRepository.save(payment);
        }
    }

    @Transactional
    public void resolveGatewayOrder(UUID orderId, String gatewayOrderId) {
        setGatewayOrder(orderId, gatewayOrderId);
    }

    @Transactional
    public void compensate(PendingCheckout checkout) {
        Order order = orderRepository.findByIdForUpdate(checkout.order().getId()).orElse(null);
        if (order == null || !order.getStatus().equals(com.ramaking.demo.order.internal.entity.OrderStatus.PENDING_PAYMENT)) {
            return;
        }
        Payment payment = paymentRepository.findByOrderIdForUpdate(order.getId()).orElse(null);
        if (payment == null || (payment.getStatus() != com.ramaking.demo.order.internal.entity.PaymentStatus.CREATED
                && payment.getStatus() != com.ramaking.demo.order.internal.entity.PaymentStatus.GATEWAY_ORDER_PENDING)) {
            return;
        }
        order.cancel();
        payment.markFailed(null);
        stockService.releaseStock(checkout.quantities());
        orderRepository.save(order);
        paymentRepository.save(payment);
    }

    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.REQUIRES_NEW)
    public void markCompensationRequired(UUID orderId) {
        Order order = orderRepository.findByIdForUpdate(orderId).orElse(null);
        if (order == null || order.getStatus() != com.ramaking.demo.order.internal.entity.OrderStatus.PENDING_PAYMENT) {
            return;
        }
        Payment payment = paymentRepository.findByOrderIdForUpdate(orderId).orElse(null);
        if (payment == null || (payment.getStatus() != com.ramaking.demo.order.internal.entity.PaymentStatus.CREATED
                && payment.getStatus() != com.ramaking.demo.order.internal.entity.PaymentStatus.GATEWAY_ORDER_PENDING)) {
            return;
        }
        payment.markCompensationRequired();
        paymentRepository.save(payment);
    }

    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.REQUIRES_NEW)
    public void recoverCompensation(UUID orderId) {
        Order order = orderRepository.findByIdForUpdate(orderId).orElse(null);
        if (order == null || order.getStatus() != com.ramaking.demo.order.internal.entity.OrderStatus.PENDING_PAYMENT) {
            return;
        }
        Payment payment = paymentRepository.findByOrderIdForUpdate(orderId).orElse(null);
        if (payment == null
                || payment.getStatus() != com.ramaking.demo.order.internal.entity.PaymentStatus.COMPENSATION_REQUIRES_RECONCILIATION) {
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

    public record PendingCheckout(Order order, Payment payment, boolean existing, Map<UUID, Integer> quantities) {
    }
}
