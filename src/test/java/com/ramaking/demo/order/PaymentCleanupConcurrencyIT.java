package com.ramaking.demo.order;

import com.ramaking.demo.customer.internal.entity.Customer;
import com.ramaking.demo.customer.internal.repository.CustomerRepository;
import com.ramaking.demo.integration.razorpay.PaymentGateway;
import com.ramaking.demo.order.internal.entity.Order;
import com.ramaking.demo.order.internal.entity.OrderStatus;
import com.ramaking.demo.order.internal.entity.Payment;
import com.ramaking.demo.order.internal.entity.PaymentStatus;
import com.ramaking.demo.order.internal.repository.OrderRepository;
import com.ramaking.demo.order.internal.repository.PaymentRepository;
import com.ramaking.demo.order.internal.service.PaymentService;
import com.ramaking.demo.order.internal.service.StaleOrderCleanupJob;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

@SpringBootTest
@ActiveProfiles("test")
@Import(com.ramaking.demo.TestcontainersConfig.class)
class PaymentCleanupConcurrencyIT {

    @Autowired PaymentService paymentService;
    @Autowired StaleOrderCleanupJob cleanupJob;
    @Autowired OrderRepository orderRepository;
    @Autowired PaymentRepository paymentRepository;
    @Autowired CustomerRepository customerRepository;
    @Autowired JdbcTemplate jdbcTemplate;
    @MockBean PaymentGateway paymentGateway;

    @DynamicPropertySource
    static void containerProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> com.ramaking.demo.TestcontainersConfig.MYSQL.getJdbcUrl());
        registry.add("spring.datasource.username", () -> com.ramaking.demo.TestcontainersConfig.MYSQL.getUsername());
        registry.add("spring.datasource.password", () -> com.ramaking.demo.TestcontainersConfig.MYSQL.getPassword());
        registry.add("spring.data.redis.host", () -> com.ramaking.demo.TestcontainersConfig.REDIS.getHost());
        registry.add("spring.data.redis.port", () -> com.ramaking.demo.TestcontainersConfig.REDIS.getFirstMappedPort());
    }

    @BeforeEach
    void clean() {
        com.ramaking.demo.TestDatabaseCleaner.clean(jdbcTemplate);
    }

    @Test
    void concurrentCaptureAndCleanupProduceOneConsistentTerminalOutcome() throws Exception {
        UUID customerId = UUID.randomUUID();
        Customer customer = new Customer("Race Customer", "race-" + customerId + "@example.test", "hash", "Address");
        customer.setId(customerId);
        customerRepository.save(customer);
        Order order = orderRepository.save(new Order(customerId, 2_000L, "Address", "race-idem"));
        Payment payment = new Payment(order, 2_000L);
        payment.setRazorpayOrderId("race_order");
        paymentRepository.save(payment);
        jdbcTemplate.update("UPDATE orders SET created_at = DATE_SUB(CURRENT_TIMESTAMP(6), INTERVAL 31 MINUTE) "
                + "WHERE id = UUID_TO_BIN(?)", order.getId().toString());

        byte[] body = ("{\"event\":\"payment.captured\",\"payload\":{\"payment\":{\"entity\":{"
                + "\"order_id\":\"race_order\",\"id\":\"race_payment\",\"amount\":2000}}}}")
                .getBytes(StandardCharsets.UTF_8);
        when(paymentGateway.verifyWebhookSignature(body, "valid")).thenReturn(true);

        CountDownLatch start = new CountDownLatch(1);
        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            Future<?> webhook = executor.submit(() -> runAfter(start, () ->
                    paymentService.handleWebhook(body, "valid", "race-event")));
            Future<?> cleanup = executor.submit(() -> runAfter(start, cleanupJob::cancelExpiredOrders));
            start.countDown();
            get(webhook);
            get(cleanup);
        } finally {
            executor.shutdownNow();
        }

        OrderStatus orderStatus = orderRepository.findById(order.getId()).orElseThrow().getStatus();
        PaymentStatus paymentStatus = paymentRepository.findById(payment.getId()).orElseThrow().getStatus();
        assertThat(orderStatus).isIn(OrderStatus.PAID, OrderStatus.CANCELLED);
        if (orderStatus == OrderStatus.PAID) {
            assertThat(paymentStatus).isEqualTo(PaymentStatus.CAPTURED);
        } else {
            assertThat(paymentStatus).isEqualTo(PaymentStatus.CAPTURED_REQUIRES_RECONCILIATION);
        }
    }

    private static void runAfter(CountDownLatch start, Runnable action) {
        try {
            start.await();
            action.run();
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(ex);
        }
    }

    private static void get(Future<?> future) throws Exception {
        try {
            future.get();
        } catch (ExecutionException ex) {
            throw new AssertionError("Concurrent operation failed", ex.getCause());
        }
    }
}
