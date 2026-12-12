package com.ramaking.demo.order;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.ramaking.demo.cart.api.CartItemDto;
import com.ramaking.demo.cart.api.CartSummaryDto;
import com.ramaking.demo.cart.internal.service.CartServiceImpl;
import com.ramaking.demo.catalog.api.ProductCatalogService;
import com.ramaking.demo.catalog.api.ProductSnapshot;
import com.ramaking.demo.catalog.api.StockService;
import com.ramaking.demo.catalog.internal.entity.Product;
import com.ramaking.demo.catalog.internal.repository.ProductRepository;
import com.ramaking.demo.integration.razorpay.PaymentGateway;
import com.ramaking.demo.customer.internal.entity.Customer;
import com.ramaking.demo.customer.internal.repository.CustomerRepository;
import com.ramaking.demo.order.api.OrderDto;
import com.ramaking.demo.order.internal.entity.OrderStatus;
import com.ramaking.demo.order.internal.repository.OrderRepository;
import com.ramaking.demo.order.internal.repository.PaymentRepository;
import com.ramaking.demo.order.internal.service.OrderService;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@SpringBootTest
@ActiveProfiles("test")
@Import(com.ramaking.demo.TestcontainersConfig.class)
class CheckoutIT {

    private static WireMockServer wireMock;

    @Autowired OrderService orderService;
    @Autowired OrderRepository orderRepository;
    @Autowired PaymentRepository paymentRepository;
    @Autowired CustomerRepository customerRepository;
    @Autowired ProductRepository productRepository;

    @MockBean CartServiceImpl cartService;
    @MockBean ProductCatalogService productCatalogService;
    @MockBean StockService stockService;
    @MockBean PaymentGateway paymentGateway;

    private final UUID customerId = UUID.randomUUID();
    private final UUID productId = UUID.randomUUID();

    @DynamicPropertySource
    static void containerProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> { com.ramaking.demo.TestcontainersConfig.MYSQL.start(); return com.ramaking.demo.TestcontainersConfig.MYSQL.getJdbcUrl(); });
        registry.add("spring.datasource.username", () -> com.ramaking.demo.TestcontainersConfig.MYSQL.getUsername());
        registry.add("spring.datasource.password", () -> com.ramaking.demo.TestcontainersConfig.MYSQL.getPassword());
        registry.add("spring.data.redis.host", () -> { com.ramaking.demo.TestcontainersConfig.REDIS.start(); return com.ramaking.demo.TestcontainersConfig.REDIS.getHost(); });
        registry.add("spring.data.redis.port", () -> com.ramaking.demo.TestcontainersConfig.REDIS.getFirstMappedPort());
    }

    @BeforeAll
    static void startWireMock() {
        wireMock = new WireMockServer(0);
        wireMock.start();
    }

    @AfterAll
    static void stopWireMock() {
        wireMock.stop();
    }

    @BeforeEach
    void cleanAndStub() {
        paymentRepository.deleteAll();
        orderRepository.deleteAll();
        productRepository.deleteAll();
        customerRepository.deleteAll();
        Customer customer = new Customer("Test Customer", "checkout-" + customerId + "@example.test", "hash", "Address");
        customer.setId(customerId);
        customerRepository.save(customer);
        Product product = new Product("Book", "Test", 1_000L, 10, true);
        product.setId(productId);
        productRepository.save(product);
        reset(cartService, productCatalogService, stockService, paymentGateway);
        when(cartService.getCart(customerId)).thenReturn(new CartSummaryDto(null,
                java.util.List.of(new CartItemDto(productId, "Book", 1_000L, 2, 2_000L)), 2_000L));
        when(productCatalogService.getProductSnapshots(any())).thenReturn(Map.of(productId,
                new ProductSnapshot(productId, "Book", 1_000L, 10, true)));
        wireMock.resetAll();
    }

    @Test
    void checkoutIsIdempotentAndUsesWireMockGateway() throws Exception {
        wireMock.stubFor(post(urlEqualTo("/v1/orders"))
                .willReturn(aResponse().withStatus(200).withBody("{\"id\":\"order_mock\"}")));
        when(paymentGateway.createGatewayOrder(anyLong(), any())).thenAnswer(invocation -> {
            HttpRequest request = HttpRequest.newBuilder(URI.create(wireMock.baseUrl() + "/v1/orders"))
                    .POST(HttpRequest.BodyPublishers.noBody()).build();
            HttpResponse<String> response = HttpClient.newHttpClient().send(request,
                    HttpResponse.BodyHandlers.ofString());
            assertThat(response.statusCode()).isEqualTo(200);
            return CompletableFuture.completedFuture(new PaymentGateway.GatewayOrder("order_mock", 2_000L, "INR"));
        });

        OrderDto first = orderService.initiateCheckout(customerId, "idem-1", "Address");
        OrderDto second = orderService.initiateCheckout(customerId, "idem-1", "Address");

        assertThat(second.orderId()).isEqualTo(first.orderId());
        verify(paymentGateway, times(1)).createGatewayOrder(2_000L, first.orderId());
        wireMock.verify(1, postRequestedFor(urlEqualTo("/v1/orders")));
    }

    @Test
    void gatewayFailureCancelsOrderAndReleasesReservedStock() {
        when(paymentGateway.createGatewayOrder(anyLong(), any()))
                .thenReturn(CompletableFuture.failedFuture(new IllegalStateException("gateway down")));

        assertThatThrownBy(() -> orderService.initiateCheckout(customerId, "idem-fail", "Address"))
                .isInstanceOf(RuntimeException.class);

        var order = orderRepository.findByCustomerIdAndIdempotencyKey(customerId, "idem-fail").orElseThrow();
        assertThat(order.getStatus()).isEqualTo(OrderStatus.CANCELLED);
        ArgumentCaptor<Map<UUID, Integer>> quantities = ArgumentCaptor.forClass(Map.class);
        verify(stockService).releaseStock(quantities.capture());
        assertThat(quantities.getValue()).containsEntry(productId, 2);
    }
}
