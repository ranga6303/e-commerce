package com.ramaking.demo.order.internal.service;

import com.ramaking.demo.cart.api.CartItemDto;
import com.ramaking.demo.cart.api.CartService;
import com.ramaking.demo.cart.api.CartSummaryDto;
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

        CartSummaryDto cart = cartService.getCart(customerId);
        if (cart.items().isEmpty()) {
            throw new BadRequestException("EMPTY_CART", "Cart must contain at least one item");
        }
        Map<UUID, ProductSnapshot> products = productCatalogService.getProductSnapshots(
                cart.items().stream().map(CartItemDto::productId).collect(Collectors.toSet()));
        if (products.size() != cart.items().size()) {
            throw new ResourceNotFoundException("One or more products are not active");
        }
        Map<UUID, Integer> quantities = new LinkedHashMap<>();
        long total = 0L;
        for (CartItemDto item : cart.items()) {
            ProductSnapshot product = products.get(item.productId());
            total = Math.addExact(total, Math.multiplyExact(product.priceInPaise(), item.quantity()));
            quantities.merge(item.productId(), item.quantity(), Integer::sum);
        }
        stockService.reserveStock(quantities);
        Order order = new Order(customerId, total, shippingAddress, idempotencyKey);
        for (CartItemDto item : cart.items()) {
            ProductSnapshot product = products.get(item.productId());
            order.addItem(new OrderItem(order, product.id(), product.title(), item.quantity(), product.priceInPaise()));
        }
        orderRepository.save(order);
        Payment payment = paymentRepository.save(new Payment(order, total));
        return new PendingCheckout(order, payment, false, quantities);
    }

    @Transactional
    public void setGatewayOrder(Payment payment, String gatewayOrderId) {
        payment.setRazorpayOrderId(gatewayOrderId);
        paymentRepository.save(payment);
    }

    @Transactional
    public void compensate(PendingCheckout checkout) {
        if (!checkout.order().getStatus().equals(com.ramaking.demo.order.internal.entity.OrderStatus.PENDING_PAYMENT)) {
            return;
        }
        checkout.order().cancel();
        checkout.payment().markFailed(null);
        stockService.releaseStock(checkout.quantities());
        orderRepository.save(checkout.order());
        paymentRepository.save(checkout.payment());
    }

    public record PendingCheckout(Order order, Payment payment, boolean existing, Map<UUID, Integer> quantities) {
    }
}
