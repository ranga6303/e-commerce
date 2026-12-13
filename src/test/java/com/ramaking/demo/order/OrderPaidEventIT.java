package com.ramaking.demo.order;

import com.ramaking.demo.TestcontainersConfig;
import com.ramaking.demo.cart.internal.entity.ShoppingCart;
import com.ramaking.demo.cart.internal.repository.ShoppingCartRepository;
import com.ramaking.demo.cart.internal.service.CartServiceImpl;
import com.ramaking.demo.catalog.internal.entity.Product;
import com.ramaking.demo.catalog.internal.repository.ProductRepository;
import com.ramaking.demo.customer.internal.entity.Customer;
import com.ramaking.demo.customer.internal.repository.CustomerRepository;
import com.ramaking.demo.integration.razorpay.PaymentGateway;
import com.ramaking.demo.order.internal.entity.Order;
import com.ramaking.demo.order.internal.entity.OrderItem;
import com.ramaking.demo.order.internal.entity.Payment;
import com.ramaking.demo.order.internal.entity.PaymentStatus;
import com.ramaking.demo.order.internal.repository.OrderRepository;
import com.ramaking.demo.order.internal.repository.PaymentRepository;
import com.ramaking.demo.order.internal.repository.ProcessedWebhookEventRepository;
import com.ramaking.demo.order.internal.service.PaymentService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.SpyBean;
import org.springframework.context.annotation.Import;
import org.springframework.modulith.events.IncompleteEventPublications;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.jdbc.core.JdbcTemplate;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.LockSupport;
import java.util.function.BooleanSupplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@SpringBootTest
@ActiveProfiles("test")
@Import(TestcontainersConfig.class)
class OrderPaidEventIT {

    private static final String EVENT_TYPE = "%OrderPaidEvent%";

    @DynamicPropertySource
    static void containerProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> {
            TestcontainersConfig.MYSQL.start();
            return TestcontainersConfig.MYSQL.getJdbcUrl();
        });
        registry.add("spring.datasource.username", () -> TestcontainersConfig.MYSQL.getUsername());
        registry.add("spring.datasource.password", () -> TestcontainersConfig.MYSQL.getPassword());
        registry.add("spring.data.redis.host", () -> {
            TestcontainersConfig.REDIS.start();
            return TestcontainersConfig.REDIS.getHost();
        });
        registry.add("spring.data.redis.port", () -> TestcontainersConfig.REDIS.getFirstMappedPort());
    }

    @Autowired PaymentService paymentService;
    @Autowired CustomerRepository customerRepository;
    @Autowired ProductRepository productRepository;
    @Autowired OrderRepository orderRepository;
    @Autowired PaymentRepository paymentRepository;
    @Autowired ShoppingCartRepository shoppingCartRepository;
    @Autowired JdbcTemplate jdbcTemplate;
    @Autowired IncompleteEventPublications incompleteEventPublications;
    @SpyBean CartServiceImpl cartService;
    @SpyBean ProcessedWebhookEventRepository webhookEventRepository;
    @org.springframework.boot.test.mock.mockito.MockBean PaymentGateway paymentGateway;

    @BeforeEach
    void clean() {
        com.ramaking.demo.TestDatabaseCleaner.clean(jdbcTemplate);
        reset(cartService, webhookEventRepository, paymentGateway);
    }

    @AfterEach
    void cleanAfterEventTest() {
        clean();
    }

    @Test
    void successfulCapturePublishesAfterCommitClearsOnlyPaidCustomerCartAndArchivesPublication() throws Exception {
        Fixture fixture = fixture("successful");
        CountDownLatch listenerEntered = new CountDownLatch(1);
        AtomicBoolean observedPaidState = new AtomicBoolean();
        doAnswer(invocation -> {
            observedPaidState.set(paymentRepository.findById(fixture.paymentId()).orElseThrow()
                    .getStatus() == PaymentStatus.CAPTURED);
            listenerEntered.countDown();
            return invocation.callRealMethod();
        }).when(cartService).consumePaidOrderItems(eq(fixture.customerId()), anyList());

        invokeCaptured(fixture, "successful-event");

        assertThat(listenerEntered.await(5, TimeUnit.SECONDS)).isTrue();
        await(() -> completedPublicationCount() == 1);
        assertThat(observedPaidState).isTrue();
        assertThat(cartItemCount(fixture.customerId())).isZero();
        assertThat(cartItemCount(fixture.otherCustomerId())).isEqualTo(1);
        assertThat(pendingPublicationCount()).isZero();
        assertThat(completedPublicationCount()).isEqualTo(1);
    }

    @Test
    void rollbackRemovesPublicationLeavesCartAndRetryPublishesSuccessfully() throws Exception {
        Fixture fixture = fixture("rollback");
        doThrow(new org.springframework.dao.DataAccessResourceFailureException("mark failed"))
                .when(webhookEventRepository).markProcessed(any(), any(), any());

        assertThatThrownBy(() -> invokeCaptured(fixture, "rollback-event"))
                .isInstanceOf(org.springframework.dao.DataAccessResourceFailureException.class);

        assertThat(orderRepository.findById(fixture.orderId()).orElseThrow().getStatus().name())
                .isEqualTo("PENDING_PAYMENT");
        assertThat(paymentRepository.findById(fixture.paymentId()).orElseThrow().getStatus())
                .isEqualTo(PaymentStatus.CREATED);
        assertThat(cartItemCount(fixture.customerId())).isEqualTo(1);
        assertThat(totalPublicationCount()).isZero();
        assertThat(processedWebhookCount()).isZero();

        reset(webhookEventRepository);
        CountDownLatch listenerEntered = successfulListener(fixture.customerId());
        invokeCaptured(fixture, "rollback-event");

        assertThat(listenerEntered.await(5, TimeUnit.SECONDS)).isTrue();
        await(() -> completedPublicationCount() == 1);
        assertThat(cartItemCount(fixture.customerId())).isZero();
        assertThat(completedPublicationCount()).isEqualTo(1);
    }

    @Test
    void listenerFailureLeavesCommittedPaymentAndIncompletePublicationWhichExplicitRepublishRecovers() throws Exception {
        Fixture fixture = fixture("recovery");
        CountDownLatch failedListenerEntered = new CountDownLatch(1);
        doAnswer(invocation -> {
            invocation.callRealMethod();
            failedListenerEntered.countDown();
            throw new IllegalStateException("deterministic cart listener failure");
        }).when(cartService).consumePaidOrderItems(eq(fixture.customerId()), anyList());

        invokeCaptured(fixture, "recovery-event");

        assertThat(failedListenerEntered.await(5, TimeUnit.SECONDS)).isTrue();
        await(() -> pendingPublicationCount() == 1);
        assertThat(orderRepository.findById(fixture.orderId()).orElseThrow().getStatus().name())
                .isEqualTo("PAID");
        assertThat(paymentRepository.findById(fixture.paymentId()).orElseThrow().getStatus())
                .isEqualTo(PaymentStatus.CAPTURED);
        assertThat(cartItemCount(fixture.customerId())).isEqualTo(1);
        assertThat(completedPublicationCount()).isZero();

        reset(cartService);
        CountDownLatch recoveredListenerEntered = successfulListener(fixture.customerId());
        incompleteEventPublications.resubmitIncompletePublicationsOlderThan(Duration.ZERO);

        assertThat(recoveredListenerEntered.await(5, TimeUnit.SECONDS)).isTrue();
        await(() -> pendingPublicationCount() == 0 && completedPublicationCount() == 1);
        assertThat(cartItemCount(fixture.customerId())).isZero();

        incompleteEventPublications.resubmitIncompletePublicationsOlderThan(Duration.ZERO);
        assertThat(completedPublicationCount()).isEqualTo(1);
        assertThat(cartItemCount(fixture.customerId())).isZero();
    }

    @Test
    void concurrentRecoveryWorkersDoNotDuplicateCartConsumption() throws Exception {
        Fixture fixture = fixture("concurrent-recovery");
        CountDownLatch failedListenerEntered = new CountDownLatch(1);
        doAnswer(invocation -> {
            invocation.callRealMethod();
            failedListenerEntered.countDown();
            throw new IllegalStateException("deterministic recovery failure");
        }).when(cartService).consumePaidOrderItems(eq(fixture.customerId()), anyList());

        invokeCaptured(fixture, "concurrent-recovery-event");
        assertThat(failedListenerEntered.await(5, TimeUnit.SECONDS)).isTrue();
        await(() -> pendingPublicationCount() == 1);

        reset(cartService);
        ExecutorService workers = Executors.newFixedThreadPool(2);
        try {
            Future<?> first = workers.submit(() -> incompleteEventPublications
                    .resubmitIncompletePublicationsOlderThan(Duration.ZERO));
            Future<?> second = workers.submit(() -> incompleteEventPublications
                    .resubmitIncompletePublicationsOlderThan(Duration.ZERO));
            first.get(5, TimeUnit.SECONDS);
            second.get(5, TimeUnit.SECONDS);
        } finally {
            workers.shutdownNow();
        }

        await(() -> pendingPublicationCount() == 0 && completedPublicationCount() == 1);
        verify(cartService, times(1)).consumePaidOrderItems(eq(fixture.customerId()), anyList());
        assertThat(cartItemCount(fixture.customerId())).isZero();
    }

    @Test
    void duplicateCaptureProducesOnePublicationAndOneCartClear() throws Exception {
        Fixture fixture = fixture("duplicate");
        CountDownLatch listenerEntered = successfulListener(fixture.customerId());

        invokeCaptured(fixture, "duplicate-event");
        invokeCaptured(fixture, "duplicate-event");

        assertThat(listenerEntered.await(5, TimeUnit.SECONDS)).isTrue();
        await(() -> completedPublicationCount() == 1);
        verify(cartService, times(1)).consumePaidOrderItems(eq(fixture.customerId()), anyList());
        assertThat(totalPublicationCount()).isEqualTo(1);
        assertThat(cartItemCount(fixture.customerId())).isZero();
    }

    @Test
    void failedAndLateCapturesDoNotPublishOrClearCart() throws Exception {
        Fixture failed = fixture("failed");
        invokeWebhook(failed, "payment.failed", "failed-event");

        assertThat(totalPublicationCount()).isZero();
        assertThat(cartItemCount(failed.customerId())).isEqualTo(1);

        Fixture late = fixture("late");
        jdbcTemplate.update("UPDATE orders SET status = 'CANCELLED' WHERE id = UUID_TO_BIN(?)",
                late.orderId().toString());
        jdbcTemplate.update("UPDATE payments SET status = 'FAILED' WHERE id = UUID_TO_BIN(?)",
                late.paymentId().toString());
        invokeCaptured(late, "late-event");

        assertThat(totalPublicationCount()).isZero();
        assertThat(cartItemCount(late.customerId())).isEqualTo(1);
    }

    @Test
    void paymentCleanupPreservesCartMutationMadeAfterCheckoutSnapshot() throws Exception {
        Fixture fixture = fixture("mutation");
        CountDownLatch listenerEntered = new CountDownLatch(1);
        CountDownLatch allowListener = new CountDownLatch(1);
        doAnswer(invocation -> {
            listenerEntered.countDown();
            assertThat(allowListener.await(5, TimeUnit.SECONDS)).isTrue();
            return invocation.callRealMethod();
        }).when(cartService).consumePaidOrderItems(eq(fixture.customerId()), anyList());

        invokeCaptured(fixture, "mutation-event");
        assertThat(listenerEntered.await(5, TimeUnit.SECONDS)).isTrue();
        cartService.addItem(fixture.customerId(), productIdFor(fixture), 1);
        allowListener.countDown();

        await(() -> completedPublicationCount() == 1);
        assertThat(cartItemCount(fixture.customerId())).isEqualTo(1);
        assertThat(cartQuantity(fixture.customerId())).isEqualTo(2);
    }

    @Test
    void paymentCleanupPreservesProductRemovedAndReaddedAfterCheckoutSnapshot() throws Exception {
        Fixture fixture = fixture("readd");
        CountDownLatch listenerEntered = new CountDownLatch(1);
        CountDownLatch allowListener = new CountDownLatch(1);
        doAnswer(invocation -> {
            listenerEntered.countDown();
            assertThat(allowListener.await(5, TimeUnit.SECONDS)).isTrue();
            return invocation.callRealMethod();
        }).when(cartService).consumePaidOrderItems(eq(fixture.customerId()), anyList());

        invokeCaptured(fixture, "readd-event");
        assertThat(listenerEntered.await(5, TimeUnit.SECONDS)).isTrue();
        UUID productId = productIdFor(fixture);
        cartService.removeItem(fixture.customerId(), productId);
        cartService.addItem(fixture.customerId(), productId, 1);
        allowListener.countDown();

        await(() -> completedPublicationCount() == 1);
        assertThat(cartItemCount(fixture.customerId())).isEqualTo(1);
        assertThat(cartQuantity(fixture.customerId())).isEqualTo(1);
    }

    private Fixture fixture(String key) {
        UUID customerId = UUID.randomUUID();
        UUID otherCustomerId = UUID.randomUUID();
        Customer customer = new Customer("Event Customer", key + "-" + customerId + "@example.test", "hash", "Address");
        customer.setId(customerId);
        Customer other = new Customer("Other Customer", key + "-" + otherCustomerId + "@example.test", "hash", "Address");
        other.setId(otherCustomerId);
        customerRepository.save(customer);
        customerRepository.save(other);

        Product product = productRepository.save(new Product("Event Product " + key, "test", 2_000L, 10, true));
        Product otherProduct = productRepository.save(new Product("Other Product " + key, "test", 3_000L, 10, true));
        cartService.addItem(customerId, product.getId(), 1);
        cartService.addItem(otherCustomerId, otherProduct.getId(), 1);

        Order order = orderRepository.save(new Order(customerId, 2_000L, "Address", key + "-idempotency"));
        var cartItem = shoppingCartRepository.findByCustomerId(customerId).orElseThrow().getItems().get(0);
        order.addItem(new OrderItem(order, product.getId(), product.getTitle(), 1, product.getPriceInPaise(),
                cartItem.getId(), cartItem.getVersion()));
        orderRepository.save(order);
        Payment payment = new Payment(order, 2_000L);
        payment.setRazorpayOrderId(key + "-gateway-order");
        paymentRepository.save(payment);
        return new Fixture(customerId, otherCustomerId, order.getId(), payment.getId(), key + "-gateway-order");
    }

    private void invokeCaptured(Fixture fixture, String eventId) {
        invokeWebhook(fixture, "payment.captured", eventId);
    }

    private void invokeWebhook(Fixture fixture, String event, String eventId) {
        byte[] body = ("{\"event\":\"" + event + "\",\"payload\":{\"payment\":{\"entity\":{"
                + "\"order_id\":\"" + fixture.gatewayOrderId() + "\",\"id\":\"pay-" + eventId
                + "\",\"amount\":2000}}}}")
                .getBytes(StandardCharsets.UTF_8);
        when(paymentGateway.verifyWebhookSignature(body, "valid")).thenReturn(true);
        paymentService.handleWebhook(body, "valid", eventId);
    }

    private CountDownLatch successfulListener(UUID customerId) throws Exception {
        CountDownLatch entered = new CountDownLatch(1);
        doAnswer(invocation -> {
            entered.countDown();
            return invocation.callRealMethod();
        }).when(cartService).consumePaidOrderItems(eq(customerId), anyList());
        return entered;
    }

    private int cartItemCount(UUID customerId) {
        return shoppingCartRepository.findByCustomerId(customerId)
                .map(cart -> cart.getItems().size()).orElse(0);
    }

    private int cartQuantity(UUID customerId) {
        return shoppingCartRepository.findByCustomerId(customerId).orElseThrow().getItems().stream()
                .mapToInt(com.ramaking.demo.cart.internal.entity.CartItem::getQuantity).sum();
    }

    private UUID productIdFor(Fixture fixture) {
        return orderRepository.findWithItemsById(fixture.orderId()).orElseThrow().getItems().get(0).getProductId();
    }

    private long totalPublicationCount() {
        return jdbcTemplate.queryForObject("SELECT COUNT(*) FROM event_publication WHERE event_type LIKE ?", Long.class, EVENT_TYPE)
                + jdbcTemplate.queryForObject("SELECT COUNT(*) FROM event_publication_archive WHERE event_type LIKE ?", Long.class, EVENT_TYPE);
    }

    private long pendingPublicationCount() {
        return jdbcTemplate.queryForObject("SELECT COUNT(*) FROM event_publication WHERE event_type LIKE ? AND completion_date IS NULL",
                Long.class, EVENT_TYPE);
    }

    private long archivedPublicationCount() {
        return jdbcTemplate.queryForObject("SELECT COUNT(*) FROM event_publication_archive WHERE event_type LIKE ? AND completion_date IS NOT NULL",
                Long.class, EVENT_TYPE);
    }

    private long completedPublicationCount() {
        return jdbcTemplate.queryForObject("SELECT COUNT(*) FROM event_publication WHERE event_type LIKE ? AND completion_date IS NOT NULL",
                Long.class, EVENT_TYPE) + archivedPublicationCount();
    }

    private long processedWebhookCount() {
        return jdbcTemplate.queryForObject("SELECT COUNT(*) FROM processed_webhook_events", Long.class);
    }

    private static void await(BooleanSupplier condition) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (!condition.getAsBoolean() && System.nanoTime() < deadline) {
            LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(10));
        }
        assertThat(condition.getAsBoolean()).isTrue();
    }

    private record Fixture(UUID customerId, UUID otherCustomerId, UUID orderId, UUID paymentId,
                           String gatewayOrderId) {
    }
}
