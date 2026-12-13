package com.ramaking.demo.order;

import com.ramaking.demo.TestDatabaseCleaner;
import com.ramaking.demo.TestcontainersConfig;
import com.ramaking.demo.catalog.internal.entity.Product;
import com.ramaking.demo.catalog.internal.repository.ProductRepository;
import com.ramaking.demo.customer.internal.entity.Customer;
import com.ramaking.demo.customer.internal.repository.CustomerRepository;
import com.ramaking.demo.integration.razorpay.PaymentGateway;
import com.ramaking.demo.order.internal.entity.Order;
import com.ramaking.demo.order.internal.entity.OrderItem;
import com.ramaking.demo.order.internal.entity.OrderStatus;
import com.ramaking.demo.order.internal.entity.Payment;
import com.ramaking.demo.order.internal.entity.PaymentStatus;
import com.ramaking.demo.order.internal.repository.OrderRepository;
import com.ramaking.demo.order.internal.repository.PaymentRepository;
import com.ramaking.demo.order.internal.service.GatewayOrderReconciliationService;
import com.ramaking.demo.order.internal.service.CheckoutTransactionService;
import com.ramaking.demo.order.internal.service.StaleOrderCleanupJob;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.ScheduledAnnotationBeanPostProcessor;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

@SpringBootTest(properties = {
        "app.scheduling.enabled=true",
        "app.scheduling.initial-delay=1000",
        "app.scheduling.stale-order-cleanup-delay=100",
        "app.scheduling.gateway-reconciliation-delay=100",
        "app.scheduling.compensation-recovery-delay=100"
})
@ActiveProfiles("test")
@Import(TestcontainersConfig.class)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class ScheduledBackgroundProcessingIT {

    @Autowired StaleOrderCleanupJob cleanupJob;
    @Autowired GatewayOrderReconciliationService reconciliationService;
    @Autowired CheckoutTransactionService checkoutTransactions;
    @Autowired OrderRepository orderRepository;
    @Autowired PaymentRepository paymentRepository;
    @Autowired CustomerRepository customerRepository;
    @Autowired ProductRepository productRepository;
    @Autowired JdbcTemplate jdbcTemplate;
    @Autowired ScheduledAnnotationBeanPostProcessor scheduledTasks;
    @MockBean PaymentGateway paymentGateway;

    @AfterAll
    void stopDedicatedSchedulers() {
        scheduledTasks.destroy();
    }

    @DynamicPropertySource
    static void containerProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> TestcontainersConfig.MYSQL.getJdbcUrl());
        registry.add("spring.datasource.username", () -> TestcontainersConfig.MYSQL.getUsername());
        registry.add("spring.datasource.password", () -> TestcontainersConfig.MYSQL.getPassword());
        registry.add("spring.data.redis.host", () -> TestcontainersConfig.REDIS.getHost());
        registry.add("spring.data.redis.port", () -> TestcontainersConfig.REDIS.getFirstMappedPort());
    }

    @BeforeEach
    void clean() {
        TestDatabaseCleaner.clean(jdbcTemplate);
    }

    @Test
    void registersBothSchedulersAndCancelsOnlyExpiredPendingOrders() {
        assertThat(scheduledTasks.getScheduledTasks()).hasSizeGreaterThanOrEqualTo(2);

        UUID customerId = UUID.randomUUID();
        Customer customer = new Customer("Scheduled Customer", "scheduled-" + customerId + "@example.test",
                "hash", "Address");
        customer.setId(customerId);
        customerRepository.save(customer);

        UUID productId = UUID.randomUUID();
        Product product = new Product("Scheduled Product", "Test", 1_000L, 5, true);
        product.setId(productId);
        productRepository.save(product);

        Order expired = order(customerId, "expired", OrderStatus.PENDING_PAYMENT);
        expired.addItem(new OrderItem(expired, productId, "Scheduled Product", 2, 1_000L));
        orderRepository.save(expired);
        Payment expiredPayment = paymentRepository.save(new Payment(expired, 2_000L));
        age(expired, 31);

        Order current = orderRepository.save(order(customerId, "current", OrderStatus.PENDING_PAYMENT));
        Payment currentPayment = paymentRepository.save(new Payment(current, 1_000L));
        Order paid = orderRepository.save(order(customerId, "paid", OrderStatus.PAID));
        Payment paidPayment = new Payment(paid, 1_000L);
        paidPayment.capture("payment-paid", "event-paid");
        paymentRepository.save(paidPayment);
        Order cancelled = orderRepository.save(order(customerId, "cancelled", OrderStatus.CANCELLED));
        Payment cancelledPayment = new Payment(cancelled, 1_000L);
        cancelledPayment.markFailed("event-cancelled");
        paymentRepository.save(cancelledPayment);

        await().atMost(java.time.Duration.ofSeconds(5)).untilAsserted(() -> {
            assertThat(orderRepository.findById(expired.getId()).orElseThrow().getStatus())
                    .isEqualTo(OrderStatus.CANCELLED);
            assertThat(paymentRepository.findById(expiredPayment.getId()).orElseThrow().getStatus())
                    .isEqualTo(PaymentStatus.FAILED);
            assertThat(productRepository.findById(productId).orElseThrow().getStockQuantity()).isEqualTo(7);
        });

        assertThat(orderRepository.findById(current.getId()).orElseThrow().getStatus())
                .isEqualTo(OrderStatus.PENDING_PAYMENT);
        assertThat(paymentRepository.findById(currentPayment.getId()).orElseThrow().getStatus())
                .isEqualTo(PaymentStatus.CREATED);
        assertThat(orderRepository.findById(paid.getId()).orElseThrow().getStatus()).isEqualTo(OrderStatus.PAID);
        assertThat(orderRepository.findById(cancelled.getId()).orElseThrow().getStatus())
                .isEqualTo(OrderStatus.CANCELLED);
        assertThat(productRepository.findById(productId).orElseThrow().getStockQuantity()).isEqualTo(7);
    }

    @Test
    void schedulerPromotesExpiredGatewayOperationsWithoutReleasingReservedStock() {
        when(paymentGateway.findGatewayOrderByReceipt(anyString()))
                .thenReturn(CompletableFuture.completedFuture(PaymentGateway.GatewayOrderLookup.inconclusive()));

        UUID customerId = UUID.randomUUID();
        Customer customer = new Customer("Reconciliation Customer", "reconciliation-" + customerId + "@example.test",
                "hash", "Address");
        customer.setId(customerId);
        customerRepository.save(customer);
        UUID productId = UUID.randomUUID();
        Product product = new Product("Reserved Product", "Test", 1_000L, 3, true);
        product.setId(productId);
        productRepository.save(product);
        jdbcTemplate.update("UPDATE products SET stock_quantity = stock_quantity - 1 WHERE id = UUID_TO_BIN(?)",
                productId.toString());

        Order order = new Order(customerId, 1_000L, "Address", "reconciliation");
        order.addItem(new OrderItem(order, productId, "Reserved Product", 1, 1_000L));
        orderRepository.save(order);
        Payment payment = paymentRepository.save(new Payment(order, 1_000L));
        checkoutTransactions.beginGatewayOrderCreation(order.getId(), "receipt-" + order.getId().toString().substring(0, 8),
                Instant.now().minusSeconds(10), Instant.now().minusSeconds(1));

        await().atMost(java.time.Duration.ofSeconds(5)).untilAsserted(() ->
                assertThat(paymentRepository.findById(payment.getId()).orElseThrow().getStatus())
                        .isEqualTo(PaymentStatus.GATEWAY_ORDER_MANUAL_REVIEW));

        assertThat(orderRepository.findById(order.getId()).orElseThrow().getStatus())
                .isEqualTo(OrderStatus.PENDING_PAYMENT);
        assertThat(productRepository.findById(productId).orElseThrow().getStockQuantity()).isEqualTo(2);
    }

    @Test
    void schedulerRecoversACompensationFailureWithoutReleasingStockTwice() {
        UUID customerId = UUID.randomUUID();
        Customer customer = new Customer("Compensation Customer", "compensation-" + customerId + "@example.test",
                "hash", "Address");
        customer.setId(customerId);
        customerRepository.save(customer);

        UUID productId = UUID.randomUUID();
        Product product = new Product("Compensation Product", "Test", 1_000L, 0, true);
        product.setId(productId);
        productRepository.save(product);

        Order order = new Order(customerId, 1_000L, "Address", "compensation-recovery");
        order.addItem(new OrderItem(order, productId, "Compensation Product", 1, 1_000L));
        orderRepository.save(order);
        Payment payment = paymentRepository.save(new Payment(order, 1_000L));
        checkoutTransactions.markCompensationRequired(order.getId());

        await().atMost(java.time.Duration.ofSeconds(5)).untilAsserted(() -> {
            assertThat(orderRepository.findById(order.getId()).orElseThrow().getStatus())
                    .isEqualTo(OrderStatus.CANCELLED);
            assertThat(paymentRepository.findById(payment.getId()).orElseThrow().getStatus())
                    .isEqualTo(PaymentStatus.FAILED);
            assertThat(productRepository.findById(productId).orElseThrow().getStockQuantity()).isEqualTo(1);
        });

        assertThat(productRepository.findById(productId).orElseThrow().getStockQuantity()).isEqualTo(1);
    }

    private Order order(UUID customerId, String key, OrderStatus status) {
        Order order = new Order(customerId, 1_000L, "Address", key);
        if (status == OrderStatus.PAID) {
            order.markPaid();
        } else if (status == OrderStatus.CANCELLED) {
            order.cancel();
        }
        return order;
    }

    private void age(Order order, int minutes) {
        jdbcTemplate.update("UPDATE orders SET created_at = DATE_SUB(CURRENT_TIMESTAMP(6), INTERVAL "
                + minutes + " MINUTE) WHERE id = UUID_TO_BIN(?)", order.getId().toString());
    }
}
