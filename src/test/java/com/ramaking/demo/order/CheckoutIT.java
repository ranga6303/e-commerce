package com.ramaking.demo.order;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.ramaking.demo.cart.api.CartItemDto;
import com.ramaking.demo.cart.api.CartSummaryDto;
import com.ramaking.demo.cart.api.CartCheckoutItem;
import com.ramaking.demo.cart.api.CartCheckoutSnapshot;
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
import com.ramaking.demo.order.internal.repository.FinancialReconciliationAuditRepository;
import com.ramaking.demo.order.internal.entity.PaymentStatus;
import com.ramaking.demo.order.internal.service.GatewayOrderReconciliationService;
import com.ramaking.demo.order.internal.service.CheckoutTransactionService;
import com.ramaking.demo.order.internal.service.ManualFinancialReconciliationService;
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
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.Map;
import java.util.UUID;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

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
    @Autowired GatewayOrderReconciliationService reconciliationService;
    @Autowired CheckoutTransactionService checkoutTransactions;
    @Autowired ManualFinancialReconciliationService manualReconciliationService;
    @Autowired FinancialReconciliationAuditRepository reconciliationAuditRepository;
    @Autowired JdbcTemplate jdbcTemplate;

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
        com.ramaking.demo.TestDatabaseCleaner.clean(jdbcTemplate);
        Customer customer = new Customer("Test Customer", "checkout-" + customerId + "@example.test", "hash", "Address");
        customer.setId(customerId);
        customerRepository.save(customer);
        Product product = new Product("Book", "Test", 1_000L, 10, true);
        product.setId(productId);
        productRepository.save(product);
        reset(cartService, productCatalogService, stockService, paymentGateway);
        when(cartService.getCart(customerId)).thenReturn(new CartSummaryDto(null,
                java.util.List.of(new CartItemDto(productId, "Book", 1_000L, 2, 2_000L)), 2_000L));
        when(cartService.checkoutSnapshot(customerId)).thenReturn(new CartCheckoutSnapshot(customerId,
                java.util.List.of(new CartCheckoutItem(UUID.randomUUID(), 0L, productId, 2))));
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
                .thenReturn(CompletableFuture.failedFuture(
                        new PaymentGateway.GatewayRejectedException("gateway rejected")));

        assertThatThrownBy(() -> orderService.initiateCheckout(customerId, "idem-fail", "Address"))
                .isInstanceOf(RuntimeException.class);

        var order = orderRepository.findByCustomerIdAndIdempotencyKey(customerId, "idem-fail").orElseThrow();
        assertThat(order.getStatus()).isEqualTo(OrderStatus.CANCELLED);
        ArgumentCaptor<Map<UUID, Integer>> quantities = ArgumentCaptor.forClass(Map.class);
        verify(stockService, times(1)).releaseStock(quantities.capture());
        assertThat(quantities.getValue()).containsEntry(productId, 2);
    }

    @Test
    void failedCompensationPersistsRecoveryStateAndRetryRestoresStockExactlyOnce() {
        when(paymentGateway.createGatewayOrder(anyLong(), any()))
                .thenReturn(CompletableFuture.failedFuture(
                        new PaymentGateway.GatewayRejectedException("gateway rejected")));
        doThrow(new IllegalStateException("database unavailable during stock release"))
                .doNothing()
                .when(stockService).releaseStock(any());

        assertThatThrownBy(() -> orderService.initiateCheckout(customerId, "idem-compensation", "Address"))
                .isInstanceOf(RuntimeException.class);

        var order = orderRepository.findByCustomerIdAndIdempotencyKey(customerId, "idem-compensation")
                .orElseThrow();
        assertThat(order.getStatus()).isEqualTo(OrderStatus.PENDING_PAYMENT);
        assertThat(paymentRepository.findByOrderId(order.getId()).orElseThrow().getStatus())
                .isEqualTo(PaymentStatus.COMPENSATION_REQUIRES_RECONCILIATION);

        OrderDto recovered = orderService.initiateCheckout(customerId, "idem-compensation", "Address");
        assertThat(recovered.status()).isEqualTo(OrderStatus.CANCELLED.name());
        assertThat(paymentRepository.findByOrderId(order.getId()).orElseThrow().getStatus())
                .isEqualTo(PaymentStatus.FAILED);

        orderService.initiateCheckout(customerId, "idem-compensation", "Address");
        verify(stockService, times(2)).releaseStock(any());
    }

    @Test
    void repeatedConfirmedGatewayFailureDoesNotCreateAnotherOrderOrGatewayRequest() {
        when(paymentGateway.createGatewayOrder(anyLong(), any()))
                .thenReturn(CompletableFuture.failedFuture(
                        new PaymentGateway.GatewayRejectedException("gateway rejected")));

        assertThatThrownBy(() -> orderService.initiateCheckout(customerId, "idem-repeat-failure", "Address"))
                .isInstanceOf(RuntimeException.class);
        OrderDto repeated = orderService.initiateCheckout(customerId, "idem-repeat-failure", "Different address");

        assertThat(repeated.status()).isEqualTo(OrderStatus.CANCELLED.name());
        verify(paymentGateway, times(1)).createGatewayOrder(2_000L, repeated.orderId());
        verify(stockService, times(1)).releaseStock(any());
    }

    @Test
    void concurrentSameCustomerIdempotencyKeyReturnsOneDurableOrderAndOneGatewayRequest() throws Exception {
        when(paymentGateway.createGatewayOrder(anyLong(), any())).thenAnswer(invocation -> {
            awaitGatewayCall();
            return CompletableFuture.completedFuture(new PaymentGateway.GatewayOrder("concurrent-gateway", 2_000L, "INR"));
        });
        ExecutorService executor = Executors.newFixedThreadPool(2);
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        try {
            Future<OrderDto> first = executor.submit(() -> checkoutConcurrently(ready, start));
            Future<OrderDto> second = executor.submit(() -> checkoutConcurrently(ready, start));
            ready.await();
            start.countDown();
            assertThat(first.get().orderId()).isEqualTo(second.get().orderId());
            verify(paymentGateway, times(1)).createGatewayOrder(2_000L, first.get().orderId());
            assertThat(orderRepository.findByCustomerIdAndIdempotencyKey(customerId, "idem-concurrent")).isPresent();
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    void mismatchedGatewayAmountIsRejectedAndCompensated() {
        when(paymentGateway.createGatewayOrder(anyLong(), any()))
                .thenReturn(CompletableFuture.completedFuture(new PaymentGateway.GatewayOrder("wrong-amount", 1_999L, "INR")));

        assertThatThrownBy(() -> orderService.initiateCheckout(customerId, "idem-wrong-amount", "Address"))
                .isInstanceOf(RuntimeException.class);

        var order = orderRepository.findByCustomerIdAndIdempotencyKey(customerId, "idem-wrong-amount").orElseThrow();
        assertThat(order.getStatus()).isEqualTo(OrderStatus.CANCELLED);
        verify(stockService, times(1)).releaseStock(any());
    }

    private OrderDto checkoutConcurrently(CountDownLatch ready, CountDownLatch start) throws Exception {
        ready.countDown();
        start.await();
        return orderService.initiateCheckout(customerId, "idem-concurrent", "Address");
    }

    private void awaitGatewayCall() {
        // Keep both database transactions in the same test window without introducing a sleep.
    }

    @Test
    void gatewayCompletingAfterFourSecondsDoesNotTriggerPrematureCompensation() {
        CompletableFuture<PaymentGateway.GatewayOrder> gatewayFuture = new CompletableFuture<>();
        CompletableFuture.delayedExecutor(4, java.util.concurrent.TimeUnit.SECONDS)
                .execute(() -> gatewayFuture.complete(new PaymentGateway.GatewayOrder("order_slow", 2_000L, "INR")));
        when(paymentGateway.createGatewayOrder(anyLong(), any())).thenReturn(gatewayFuture);

        OrderDto result = orderService.initiateCheckout(customerId, "idem-slow", "Address");

        assertThat(result.razorpayOrderId()).isEqualTo("order_slow");
        verify(stockService, never()).releaseStock(any());
        assertThat(orderRepository.findByCustomerIdAndIdempotencyKey(customerId, "idem-slow")
                .orElseThrow().getStatus()).isEqualTo(OrderStatus.PENDING_PAYMENT);
    }

    @Test
    void gatewayExceedingEffectiveDeadlineCompensatesExactlyOnce() {
        CompletableFuture<PaymentGateway.GatewayOrder> gatewayFuture = new CompletableFuture<>();
        when(paymentGateway.createGatewayOrder(anyLong(), any())).thenReturn(gatewayFuture);

        assertThatThrownBy(() -> orderService.initiateCheckout(customerId, "idem-timeout", "Address"))
                .isInstanceOf(RuntimeException.class);

        var order = orderRepository.findByCustomerIdAndIdempotencyKey(customerId, "idem-timeout").orElseThrow();
        assertThat(order.getStatus()).isEqualTo(OrderStatus.PENDING_PAYMENT);
        assertThat(paymentRepository.findByOrderId(order.getId()).orElseThrow().getStatus())
                .isEqualTo(PaymentStatus.GATEWAY_ORDER_REQUIRES_RECONCILIATION);
        verify(stockService, never()).releaseStock(any());
        assertThat(gatewayFuture.isCancelled()).isTrue();
    }

    @Test
    void ambiguousOutcomeUsesStableReceiptAndRepeatedCheckoutDoesNotCreateAnotherGatewayOrder() {
        when(paymentGateway.createGatewayOrder(anyLong(), any()))
                .thenReturn(CompletableFuture.failedFuture(
                        new PaymentGateway.GatewayAmbiguousException("HTTP 500", null)));

        assertThatThrownBy(() -> orderService.initiateCheckout(customerId, "idem-ambiguous", "Address"))
                .isInstanceOf(RuntimeException.class);
        OrderDto repeated = orderService.initiateCheckout(customerId, "idem-ambiguous", "Address");

        assertThat(repeated.razorpayOrderId()).isNull();
        verify(paymentGateway, times(1)).createGatewayOrder(2_000L, repeated.orderId());
        verify(stockService, never()).releaseStock(any());
        assertThat(paymentRepository.findByOrderId(repeated.orderId()).orElseThrow().getGatewayReceipt())
                .isEqualTo(repeated.orderId().toString());
    }

    @Test
    void reconciliationCanAttachAnOrderFoundByStableReceipt() {
        when(paymentGateway.createGatewayOrder(anyLong(), any()))
                .thenReturn(CompletableFuture.failedFuture(
                        new PaymentGateway.GatewayAmbiguousException("timeout", null)));
        assertThatThrownBy(() -> orderService.initiateCheckout(customerId, "idem-reconcile", "Address"))
                .isInstanceOf(RuntimeException.class);
        var order = orderRepository.findByCustomerIdAndIdempotencyKey(customerId, "idem-reconcile").orElseThrow();
        when(paymentGateway.findGatewayOrderByReceipt(order.getId().toString()))
                .thenReturn(CompletableFuture.completedFuture(
                        PaymentGateway.GatewayOrderLookup.found(
                                new PaymentGateway.GatewayOrder("order-reconciled", 2_000L, "INR"))));

        reconciliationService.reconcile(paymentRepository.findByOrderId(order.getId()).orElseThrow().getId());

        assertThat(paymentRepository.findByOrderId(order.getId()).orElseThrow().getRazorpayOrderId())
                .isEqualTo("order-reconciled");
        assertThat(paymentRepository.findByOrderId(order.getId()).orElseThrow().getStatus())
                .isEqualTo(PaymentStatus.CREATED);
    }

    @Test
    void reconciliationCannotAttachGatewayOrderAfterCleanupWinsTheDatabaseLock() {
        when(paymentGateway.createGatewayOrder(anyLong(), any()))
                .thenReturn(CompletableFuture.failedFuture(
                        new PaymentGateway.GatewayAmbiguousException("timeout", null)));
        assertThatThrownBy(() -> orderService.initiateCheckout(customerId, "idem-race-cleanup", "Address"))
                .isInstanceOf(RuntimeException.class);

        var order = orderRepository.findByCustomerIdAndIdempotencyKey(customerId, "idem-race-cleanup")
                .orElseThrow();
        var payment = paymentRepository.findByOrderId(order.getId()).orElseThrow();
        reconciliationService.expireIfStillUnresolved(order.getId());
        checkoutTransactions.setGatewayOrder(order.getId(), "late-gateway-order");

        assertThat(orderRepository.findById(order.getId()).orElseThrow().getStatus())
                .isEqualTo(OrderStatus.CANCELLED);
        assertThat(paymentRepository.findById(payment.getId()).orElseThrow().getStatus())
                .isEqualTo(PaymentStatus.FAILED);
        assertThat(paymentRepository.findById(payment.getId()).orElseThrow().getRazorpayOrderId())
                .isNull();
    }

    @Test
    void reconciliationRejectsGatewayOrderWithWrongCurrency() {
        when(paymentGateway.createGatewayOrder(anyLong(), any()))
                .thenReturn(CompletableFuture.failedFuture(
                        new PaymentGateway.GatewayAmbiguousException("timeout", null)));
        assertThatThrownBy(() -> orderService.initiateCheckout(customerId, "idem-currency", "Address"))
                .isInstanceOf(RuntimeException.class);
        var order = orderRepository.findByCustomerIdAndIdempotencyKey(customerId, "idem-currency").orElseThrow();
        var payment = paymentRepository.findByOrderId(order.getId()).orElseThrow();
        when(paymentGateway.findGatewayOrderByReceipt(payment.getGatewayReceipt()))
                .thenReturn(CompletableFuture.completedFuture(PaymentGateway.GatewayOrderLookup.found(
                        new PaymentGateway.GatewayOrder("order-wrong-currency", payment.getAmountInPaise(), "USD"))));

        assertThatThrownBy(() -> reconciliationService.reconcile(payment.getId()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("currency");

        assertThat(paymentRepository.findById(payment.getId()).orElseThrow().getStatus())
                .isEqualTo(PaymentStatus.GATEWAY_ORDER_REQUIRES_RECONCILIATION);
        assertThat(paymentRepository.findById(payment.getId()).orElseThrow().getRazorpayOrderId())
                .isNull();
    }

    @Test
    void unavailableReconciliationMovesExpiredOperationToManualReviewWithoutReleasingStock() {
        when(paymentGateway.createGatewayOrder(anyLong(), any()))
                .thenReturn(CompletableFuture.failedFuture(
                        new PaymentGateway.GatewayAmbiguousException("timeout", null)));
        assertThatThrownBy(() -> orderService.initiateCheckout(customerId, "idem-manual", "Address"))
                .isInstanceOf(RuntimeException.class);
        var order = orderRepository.findByCustomerIdAndIdempotencyKey(customerId, "idem-manual").orElseThrow();
        var payment = paymentRepository.findByOrderId(order.getId()).orElseThrow();
        when(paymentGateway.findGatewayOrderByReceipt(payment.getGatewayReceipt()))
                .thenReturn(CompletableFuture.failedFuture(
                        new PaymentGateway.GatewayLookupUnavailableException("lookup unavailable", null)));
        reconciliationService.reconcile(payment.getId());

        assertThat(paymentRepository.findById(payment.getId()).orElseThrow().getStatus())
                .isEqualTo(PaymentStatus.GATEWAY_ORDER_MANUAL_REVIEW);
        verify(stockService, never()).releaseStock(any());
    }

    @Test
    void manualReconciliationRequiresGatewayEvidenceAndAuditsAnIdempotentAttachment() {
        when(paymentGateway.createGatewayOrder(anyLong(), any()))
                .thenReturn(CompletableFuture.failedFuture(
                        new PaymentGateway.GatewayAmbiguousException("timeout", null)));
        assertThatThrownBy(() -> orderService.initiateCheckout(customerId, "idem-operator", "Address"))
                .isInstanceOf(RuntimeException.class);
        var order = orderRepository.findByCustomerIdAndIdempotencyKey(customerId, "idem-operator").orElseThrow();
        var payment = paymentRepository.findByOrderId(order.getId()).orElseThrow();
        when(paymentGateway.findGatewayOrderByReceipt(payment.getGatewayReceipt()))
                .thenReturn(CompletableFuture.completedFuture(PaymentGateway.GatewayOrderLookup.found(
                        new PaymentGateway.GatewayOrder("verified-gateway-order", payment.getAmountInPaise(), "INR"))));

        var first = manualReconciliationService.attachVerifiedGatewayOrder(payment.getId(), "operator-42",
                "Verified provider order in the gateway dashboard", "reconcile-1");
        var second = manualReconciliationService.attachVerifiedGatewayOrder(payment.getId(), "operator-42",
                "Repeated request", "reconcile-1");

        assertThat(first.getId()).isEqualTo(second.getId());
        assertThat(first.getOperatorId()).isEqualTo("operator-42");
        assertThat(first.getAction()).isEqualTo("ATTACH_VERIFIED_GATEWAY_ORDER");
        assertThat(paymentRepository.findById(payment.getId()).orElseThrow().getRazorpayOrderId())
                .isEqualTo("verified-gateway-order");
        assertThat(reconciliationAuditRepository.findByPaymentIdAndIdempotencyKey(payment.getId(), "reconcile-1"))
                .isPresent();
    }

    @Test
    void manualReconciliationRejectsMismatchedGatewayEvidence() {
        when(paymentGateway.createGatewayOrder(anyLong(), any()))
                .thenReturn(CompletableFuture.failedFuture(
                        new PaymentGateway.GatewayAmbiguousException("timeout", null)));
        assertThatThrownBy(() -> orderService.initiateCheckout(customerId, "idem-operator-mismatch", "Address"))
                .isInstanceOf(RuntimeException.class);
        var order = orderRepository.findByCustomerIdAndIdempotencyKey(customerId, "idem-operator-mismatch")
                .orElseThrow();
        var payment = paymentRepository.findByOrderId(order.getId()).orElseThrow();
        when(paymentGateway.findGatewayOrderByReceipt(payment.getGatewayReceipt()))
                .thenReturn(CompletableFuture.completedFuture(PaymentGateway.GatewayOrderLookup.found(
                        new PaymentGateway.GatewayOrder("wrong-gateway-order", payment.getAmountInPaise() - 1, "INR"))));

        assertThatThrownBy(() -> manualReconciliationService.attachVerifiedGatewayOrder(payment.getId(),
                "operator-42", "Evidence mismatch", "reconcile-mismatch"))
                .isInstanceOf(com.ramaking.demo.common.exception.BadRequestException.class);
        assertThat(paymentRepository.findById(payment.getId()).orElseThrow().getRazorpayOrderId()).isNull();
    }
}
