package com.ramaking.demo.order;

import com.ramaking.demo.catalog.internal.entity.Product;
import com.ramaking.demo.catalog.internal.repository.ProductRepository;
import com.ramaking.demo.catalog.api.StockService;
import com.ramaking.demo.customer.internal.entity.Customer;
import com.ramaking.demo.customer.internal.repository.CustomerRepository;
import com.ramaking.demo.order.internal.entity.Order;
import com.ramaking.demo.order.internal.entity.OrderItem;
import com.ramaking.demo.order.internal.entity.OrderStatus;
import com.ramaking.demo.order.internal.entity.Payment;
import com.ramaking.demo.order.internal.entity.PaymentStatus;
import com.ramaking.demo.order.internal.repository.OrderRepository;
import com.ramaking.demo.order.internal.repository.PaymentRepository;
import com.ramaking.demo.order.internal.service.StaleOrderCleanupJob;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.SpyBean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.util.UUID;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.argThat;
import static org.mockito.Mockito.doThrow;

@SpringBootTest
@ActiveProfiles("test")
@Import(com.ramaking.demo.TestcontainersConfig.class)
class StaleOrderCleanupIT {

    @Autowired StaleOrderCleanupJob cleanupJob;
    @Autowired OrderRepository orderRepository;
    @Autowired PaymentRepository paymentRepository;
    @Autowired CustomerRepository customerRepository;
    @Autowired ProductRepository productRepository;
    @Autowired JdbcTemplate jdbcTemplate;
    @SpyBean StockService stockService;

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
    void cancelsOneExpiredOrderAndDoesNotReleaseStockTwice() {
        UUID customerId = UUID.randomUUID();
        UUID productId = UUID.randomUUID();
        Customer customer = new Customer("Cleanup Customer", "cleanup-" + customerId + "@example.test", "hash", "Address");
        customer.setId(customerId);
        customerRepository.save(customer);
        Product product = new Product("Cleanup Product", "Test", 1_000L, 5, true);
        product.setId(productId);
        productRepository.save(product);
        Order order = new Order(customerId, 2_000L, "Address", "cleanup-idem");
        order.addItem(new OrderItem(order, productId, "Cleanup Product", 2, 1_000L));
        orderRepository.save(order);
        Payment payment = paymentRepository.save(new Payment(order, 2_000L));
        jdbcTemplate.update("UPDATE orders SET created_at = DATE_SUB(CURRENT_TIMESTAMP(6), INTERVAL 31 MINUTE) "
                + "WHERE id = UUID_TO_BIN(?)", order.getId().toString());

        cleanupJob.cancelExpiredOrders();
        cleanupJob.cancelExpiredOrders();

        assertThat(orderRepository.findById(order.getId()).orElseThrow().getStatus()).isEqualTo(OrderStatus.CANCELLED);
        assertThat(paymentRepository.findById(payment.getId()).orElseThrow().getStatus()).isEqualTo(PaymentStatus.FAILED);
        assertThat(productRepository.findById(productId).orElseThrow().getStockQuantity()).isEqualTo(7);
    }

    @Test
    void continuesBatchAfterFailureAndRetriesFailedOrderOnNextRun() {
        UUID customerId = UUID.randomUUID();
        Customer customer = new Customer("Batch Cleanup Customer", "batch-" + customerId + "@example.test", "hash", "Address");
        customer.setId(customerId);
        customerRepository.save(customer);

        UUID firstProductId = UUID.randomUUID();
        UUID failedProductId = UUID.randomUUID();
        UUID lastProductId = UUID.randomUUID();
        saveProduct(firstProductId, "First Product");
        saveProduct(failedProductId, "Failed Product");
        saveProduct(lastProductId, "Last Product");

        CleanupFixture first = saveExpiredOrder(customerId, firstProductId, "batch-first", 33);
        CleanupFixture failed = saveExpiredOrder(customerId, failedProductId, "batch-failed", 32);
        CleanupFixture last = saveExpiredOrder(customerId, lastProductId, "batch-last", 31);

        doThrow(new IllegalStateException("deterministic stock failure"))
                .doCallRealMethod()
                .when(stockService).releaseStock(argThat(quantities -> quantities.containsKey(failedProductId)));

        cleanupJob.cancelExpiredOrders();

        assertCancelled(first, firstProductId);
        assertPending(failed);
        assertCancelled(last, lastProductId);
        assertThat(productRepository.findById(failedProductId).orElseThrow().getStockQuantity()).isEqualTo(5);

        cleanupJob.cancelExpiredOrders();
        cleanupJob.cancelExpiredOrders();

        assertCancelled(failed, failedProductId);
        assertThat(productRepository.findById(firstProductId).orElseThrow().getStockQuantity()).isEqualTo(6);
        assertThat(productRepository.findById(failedProductId).orElseThrow().getStockQuantity()).isEqualTo(6);
        assertThat(productRepository.findById(lastProductId).orElseThrow().getStockQuantity()).isEqualTo(6);
    }

    @Test
    void preservesNonExpiredPaidAndAlreadyCancelledOrders() {
        UUID customerId = UUID.randomUUID();
        Customer customer = new Customer("Preserved Cleanup Customer", "preserved-" + customerId + "@example.test",
                "hash", "Address");
        customer.setId(customerId);
        customerRepository.save(customer);
        UUID productId = UUID.randomUUID();
        saveProduct(productId, "Preserved Product");

        CleanupFixture current = saveExpiredOrder(customerId, productId, "current", 29);
        Order paid = new Order(customerId, 1_000L, "Address", "paid-preserved");
        paid.addItem(new OrderItem(paid, productId, "Product", 1, 1_000L));
        paid.markPaid();
        orderRepository.save(paid);
        Payment paidPayment = new Payment(paid, 1_000L);
        paidPayment.capture("paid-payment", "paid-event");
        paymentRepository.save(paidPayment);

        Order cancelled = new Order(customerId, 1_000L, "Address", "cancelled-preserved");
        cancelled.addItem(new OrderItem(cancelled, productId, "Product", 1, 1_000L));
        cancelled.cancel();
        orderRepository.save(cancelled);
        Payment cancelledPayment = new Payment(cancelled, 1_000L);
        cancelledPayment.markFailed("cancelled-event");
        paymentRepository.save(cancelledPayment);

        cleanupJob.cancelExpiredOrders();

        assertPending(current);
        assertThat(orderRepository.findById(paid.getId()).orElseThrow().getStatus()).isEqualTo(OrderStatus.PAID);
        assertThat(orderRepository.findById(cancelled.getId()).orElseThrow().getStatus())
                .isEqualTo(OrderStatus.CANCELLED);
        assertThat(productRepository.findById(productId).orElseThrow().getStockQuantity()).isEqualTo(5);
    }

    @Test
    void processesExactlyTheConfiguredBatchBoundaryAcrossRepeatedRuns() {
        UUID customerId = UUID.randomUUID();
        Customer customer = new Customer("Boundary Cleanup Customer", "boundary-" + customerId + "@example.test",
                "hash", "Address");
        customer.setId(customerId);
        customerRepository.save(customer);
        UUID productId = UUID.randomUUID();
        Product product = new Product("Boundary Product", "Test", 1_000L, 0, true);
        product.setId(productId);
        productRepository.save(product);

        List<CleanupFixture> fixtures = java.util.stream.IntStream.range(0, 51)
                .mapToObj(index -> saveExpiredOrder(customerId, productId, "boundary-" + index, 31))
                .toList();

        cleanupJob.cancelExpiredOrders();
        assertThat(fixtures.stream()
                .filter(fixture -> orderRepository.findById(fixture.order().getId()).orElseThrow()
                        .getStatus() == OrderStatus.CANCELLED)
                .count()).isEqualTo(50);
        assertThat(productRepository.findById(productId).orElseThrow().getStockQuantity()).isEqualTo(50);

        cleanupJob.cancelExpiredOrders();
        assertThat(productRepository.findById(productId).orElseThrow().getStockQuantity()).isEqualTo(51);
        assertThat(fixtures).allSatisfy(fixture -> assertThat(
                orderRepository.findById(fixture.order().getId()).orElseThrow().getStatus())
                .isEqualTo(OrderStatus.CANCELLED));
    }

    @Test
    void concurrentCleanupWorkersReleaseStockOnlyOnce() throws Exception {
        UUID customerId = UUID.randomUUID();
        Customer customer = new Customer("Concurrent Cleanup Customer", "concurrent-" + customerId + "@example.test",
                "hash", "Address");
        customer.setId(customerId);
        customerRepository.save(customer);
        UUID productId = UUID.randomUUID();
        saveProduct(productId, "Concurrent Product");
        CleanupFixture fixture = saveExpiredOrder(customerId, productId, "concurrent", 31);

        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            Future<?> first = executor.submit(cleanupJob::cancelExpiredOrders);
            Future<?> second = executor.submit(cleanupJob::cancelExpiredOrders);
            first.get();
            second.get();
        } finally {
            executor.shutdownNow();
        }

        assertCancelled(fixture, productId);
    }

    private void saveProduct(UUID productId, String title) {
        Product product = new Product(title, "Test", 1_000L, 5, true);
        product.setId(productId);
        productRepository.save(product);
    }

    private CleanupFixture saveExpiredOrder(UUID customerId, UUID productId, String key, int ageMinutes) {
        Order order = new Order(customerId, 1_000L, "Address", key);
        order.addItem(new OrderItem(order, productId, "Product", 1, 1_000L));
        orderRepository.save(order);
        Payment payment = paymentRepository.save(new Payment(order, 1_000L));
        jdbcTemplate.update("UPDATE orders SET created_at = DATE_SUB(CURRENT_TIMESTAMP(6), INTERVAL "
                + ageMinutes + " MINUTE) WHERE id = UUID_TO_BIN(?)", order.getId().toString());
        return new CleanupFixture(order, payment);
    }

    private void assertCancelled(CleanupFixture fixture, UUID productId) {
        assertThat(orderRepository.findById(fixture.order().getId()).orElseThrow().getStatus())
                .isEqualTo(OrderStatus.CANCELLED);
        assertThat(paymentRepository.findById(fixture.payment().getId()).orElseThrow().getStatus())
                .isEqualTo(PaymentStatus.FAILED);
        assertThat(productRepository.findById(productId).orElseThrow().getStockQuantity()).isEqualTo(6);
    }

    private void assertPending(CleanupFixture fixture) {
        assertThat(orderRepository.findById(fixture.order().getId()).orElseThrow().getStatus())
                .isEqualTo(OrderStatus.PENDING_PAYMENT);
        assertThat(paymentRepository.findById(fixture.payment().getId()).orElseThrow().getStatus())
                .isEqualTo(PaymentStatus.CREATED);
    }

    private record CleanupFixture(Order order, Payment payment) {
    }
}
