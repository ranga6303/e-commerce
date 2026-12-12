package com.ramaking.demo.order;

import com.ramaking.demo.cart.api.CartItemDto;
import com.ramaking.demo.cart.api.CartSummaryDto;
import com.ramaking.demo.cart.internal.service.CartServiceImpl;
import com.ramaking.demo.catalog.api.ProductCatalogService;
import com.ramaking.demo.catalog.api.ProductSnapshot;
import com.ramaking.demo.catalog.internal.entity.Product;
import com.ramaking.demo.catalog.internal.repository.ProductRepository;
import com.ramaking.demo.cart.api.CartService;
import com.ramaking.demo.customer.internal.entity.Customer;
import com.ramaking.demo.customer.internal.repository.CustomerRepository;
import com.ramaking.demo.integration.razorpay.PaymentGateway;
import com.ramaking.demo.order.internal.repository.OrderRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@SpringBootTest
@ActiveProfiles("test")
@Import(com.ramaking.demo.TestcontainersConfig.class)
class OrderConcurrencyTest {

    @Autowired ProductRepository productRepository;
    @Autowired CustomerRepository customerRepository;
    @Autowired OrderRepository orderRepository;

    @MockBean CartServiceImpl cartService;
    @MockBean ProductCatalogService productCatalogService;
    @MockBean PaymentGateway paymentGateway;

    private UUID productId;
    private final List<UUID> customerIds = new ArrayList<>();

    @DynamicPropertySource
    static void containerProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> {
            com.ramaking.demo.TestcontainersConfig.MYSQL.start();
            return com.ramaking.demo.TestcontainersConfig.MYSQL.getJdbcUrl();
        });
        registry.add("spring.datasource.username", () -> com.ramaking.demo.TestcontainersConfig.MYSQL.getUsername());
        registry.add("spring.datasource.password", () -> com.ramaking.demo.TestcontainersConfig.MYSQL.getPassword());
        registry.add("spring.data.redis.host", () -> {
            com.ramaking.demo.TestcontainersConfig.REDIS.start();
            return com.ramaking.demo.TestcontainersConfig.REDIS.getHost();
        });
        registry.add("spring.data.redis.port", () -> com.ramaking.demo.TestcontainersConfig.REDIS.getFirstMappedPort());
    }

    @BeforeEach
    void arrange() {
        orderRepository.deleteAll();
        productRepository.deleteAll();
        customerRepository.deleteAll();
        reset(cartService, productCatalogService, paymentGateway);

        productId = UUID.randomUUID();
        Product product = new Product("Concurrency Product", "Stress fixture", 100L, 10, true);
        product.setId(productId);
        productRepository.saveAndFlush(product);

        customerIds.clear();
        for (int i = 0; i < 50; i++) {
            UUID customerId = UUID.randomUUID();
            Customer customer = new Customer("Customer " + i, "concurrency-" + i + "@example.test", "hash", "Address");
            customer.setId(customerId);
            customerRepository.save(customer);
            customerIds.add(customerId);
        }
        customerRepository.flush();

        when(cartService.getCart(any())).thenAnswer(invocation ->
                new CartSummaryDto(null, List.of(new CartItemDto(productId, "Concurrency Product", 100L, 1, 100L)), 100L));
        when(productCatalogService.getProductSnapshots(any())).thenReturn(
                java.util.Map.of(productId, new ProductSnapshot(productId, "Concurrency Product", 100L, 10, true)));
        when(paymentGateway.createGatewayOrder(anyLong(), any()))
                .thenAnswer(invocation -> java.util.concurrent.CompletableFuture.completedFuture(
                        new PaymentGateway.GatewayOrder("gateway-" + UUID.randomUUID(), 100L, "INR")));
    }

    @Test
    void atomicReservationAllowsExactlyTenOfFiftyConcurrentCheckouts() throws Exception {
        int workers = 50;
        CountDownLatch ready = new CountDownLatch(workers);
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService executor = Executors.newFixedThreadPool(workers);
        List<Future<Boolean>> results = new ArrayList<>();
        try {
            for (int i = 0; i < workers; i++) {
                UUID customerId = customerIds.get(i);
                results.add(executor.submit(() -> {
                    ready.countDown();
                    start.await();
                    try {
                        orderService().initiateCheckout(customerId, "concurrency-" + customerId, "Address");
                        return true;
                    } catch (com.ramaking.demo.common.exception.InsufficientStockException ex) {
                        return false;
                    }
                }));
            }
            ready.await();
            start.countDown();
            long successes = 0;
            long conflicts = 0;
            for (Future<Boolean> result : results) {
                if (result.get()) successes++;
                else conflicts++;
            }
            assertThat(successes).isEqualTo(10);
            assertThat(conflicts).isEqualTo(40);
            assertThat(productRepository.findById(productId).orElseThrow().getStockQuantity()).isZero();
        } finally {
            executor.shutdownNow();
        }
    }

    private com.ramaking.demo.order.internal.service.OrderService orderService() {
        return applicationOrderService;
    }

    @Autowired
    private com.ramaking.demo.order.internal.service.OrderService applicationOrderService;
}
