package com.ramaking.demo.order;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ramaking.demo.integration.razorpay.PaymentGateway;
import com.ramaking.demo.customer.internal.entity.Customer;
import com.ramaking.demo.customer.internal.repository.CustomerRepository;
import com.ramaking.demo.order.internal.entity.Order;
import com.ramaking.demo.order.internal.entity.Payment;
import com.ramaking.demo.order.internal.entity.PaymentStatus;
import com.ramaking.demo.order.internal.repository.OrderRepository;
import com.ramaking.demo.order.internal.repository.PaymentRepository;
import com.ramaking.demo.order.internal.repository.ProcessedWebhookEventRepository;
import com.ramaking.demo.order.internal.service.PaymentService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.boot.test.mock.mockito.SpyBean;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

@SpringBootTest
@ActiveProfiles("test")
@Import(com.ramaking.demo.TestcontainersConfig.class)
class PaymentWebhookIT {

    @DynamicPropertySource
    static void containerProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> { com.ramaking.demo.TestcontainersConfig.MYSQL.start(); return com.ramaking.demo.TestcontainersConfig.MYSQL.getJdbcUrl(); });
        registry.add("spring.datasource.username", () -> com.ramaking.demo.TestcontainersConfig.MYSQL.getUsername());
        registry.add("spring.datasource.password", () -> com.ramaking.demo.TestcontainersConfig.MYSQL.getPassword());
        registry.add("spring.data.redis.host", () -> { com.ramaking.demo.TestcontainersConfig.REDIS.start(); return com.ramaking.demo.TestcontainersConfig.REDIS.getHost(); });
        registry.add("spring.data.redis.port", () -> com.ramaking.demo.TestcontainersConfig.REDIS.getFirstMappedPort());
    }

    @Autowired PaymentService paymentService;
    @Autowired OrderRepository orderRepository;
    @Autowired PaymentRepository paymentRepository;
    @Autowired CustomerRepository customerRepository;
    @Autowired ObjectMapper objectMapper;
    @Autowired JdbcTemplate jdbcTemplate;
    @MockBean PaymentGateway paymentGateway;
    @SpyBean ProcessedWebhookEventRepository webhookEventRepository;

    @BeforeEach
    void clean() {
        com.ramaking.demo.TestDatabaseCleaner.clean(jdbcTemplate);
        reset(paymentGateway);
    }

    @Test
    void capturesOnceAndDeduplicatesTheSecondWebhook() throws Exception {
        UUID customerId = UUID.randomUUID();
        Customer customer = new Customer("Webhook Customer", "webhook-" + customerId + "@example.test", "hash", "Address");
        customer.setId(customerId);
        customerRepository.save(customer);
        Order order = orderRepository.save(new Order(customerId, 2_000L, "Address", "webhook-idem"));
        Payment payment = paymentRepository.save(new Payment(order, 2_000L));
        payment.setRazorpayOrderId("pay_order_1");
        paymentRepository.save(payment);
        byte[] body = ("{\"event\":\"payment.captured\",\"payload\":{\"payment\":{\"entity\":{"
                + "\"order_id\":\"pay_order_1\",\"id\":\"pay_1\",\"amount\":2000}}}}")
                .getBytes(StandardCharsets.UTF_8);
        when(paymentGateway.verifyWebhookSignature(body, "valid")).thenReturn(true);

        paymentService.handleWebhook(body, "valid", "evt-1");
        paymentService.handleWebhook(body, "valid", "evt-1");

        assertThat(paymentRepository.findById(payment.getId()).orElseThrow().getStatus())
                .isEqualTo(PaymentStatus.CAPTURED);
        assertThat(orderRepository.findById(order.getId()).orElseThrow().getStatus().name()).isEqualTo("PAID");
        assertThat(eventPublicationCount()).isGreaterThan(0);
        assertThat(processedEventCount("evt-1")).isEqualTo(1);
    }

    @Test
    @Transactional
    void mysqlAffectedRowsDistinguishInsertFromDuplicateNoOp() {
        UUID customerId = UUID.randomUUID();
        Customer customer = new Customer("Row Count Customer", "row-count-" + customerId + "@example.test", "hash", "Address");
        customer.setId(customerId);
        customerRepository.save(customer);
        Order order = orderRepository.save(new Order(customerId, 2_000L, "Address", "row-count-idem"));
        Payment payment = paymentRepository.save(new Payment(order, 2_000L));
        UUID paymentId = payment.getId();
        UUID eventRecordId = UUID.randomUUID();
        byte[] paymentBytes = uuidBytes(paymentId);

        int inserted = webhookEventRepository.registerIfNew(uuidBytes(eventRecordId), "RAZORPAY",
                "direct-row-count-event", paymentBytes, "payment.captured", java.time.Instant.now());
        int duplicate = webhookEventRepository.registerIfNew(uuidBytes(UUID.randomUUID()), "RAZORPAY",
                "direct-row-count-event", paymentBytes, "payment.captured", java.time.Instant.now());

        assertThat(inserted).isEqualTo(1);
        assertThat(duplicate).isEqualTo(0);
    }

    private static byte[] uuidBytes(UUID value) {
        return java.nio.ByteBuffer.allocate(16)
                .putLong(value.getMostSignificantBits())
                .putLong(value.getLeastSignificantBits())
                .array();
    }

    @Test
    void capturesAfterCancellationAndPersistsReconciliationOutcome() throws Exception {
        UUID customerId = UUID.randomUUID();
        Customer customer = new Customer("Late Capture Customer", "late-" + customerId + "@example.test", "hash", "Address");
        customer.setId(customerId);
        customerRepository.save(customer);
        Order order = orderRepository.save(new Order(customerId, 2_000L, "Address", "late-idem"));
        Payment payment = new Payment(order, 2_000L);
        payment.setRazorpayOrderId("late_order");
        order.cancel();
        payment.markFailed(null);
        paymentRepository.save(payment);
        orderRepository.save(order);
        byte[] body = capturedBody("late_order", "late_pay");
        when(paymentGateway.verifyWebhookSignature(body, "valid")).thenReturn(true);
        long publicationsBefore = eventPublicationCount();

        paymentService.handleWebhook(body, "valid", "late-event");

        assertThat(orderRepository.findById(order.getId()).orElseThrow().getStatus().name()).isEqualTo("CANCELLED");
        assertThat(paymentRepository.findById(payment.getId()).orElseThrow().getStatus())
                .isEqualTo(PaymentStatus.CAPTURED_REQUIRES_RECONCILIATION);
        assertThat(eventPublicationCount()).isEqualTo(publicationsBefore);
    }

    @Test
    void repeatedLateCaptureIsIdempotentAndDoesNotReleaseStockAgain() throws Exception {
        UUID customerId = UUID.randomUUID();
        Customer customer = new Customer("Repeated Late Customer", "late-repeat-" + customerId + "@example.test", "hash", "Address");
        customer.setId(customerId);
        customerRepository.save(customer);
        Order order = orderRepository.save(new Order(customerId, 2_000L, "Address", "late-repeat-idem"));
        Payment payment = new Payment(order, 2_000L);
        payment.setRazorpayOrderId("late_repeat_order");
        order.cancel();
        payment.markFailed(null);
        paymentRepository.save(payment);
        orderRepository.save(order);
        byte[] body = capturedBody("late_repeat_order", "late_repeat_pay");
        when(paymentGateway.verifyWebhookSignature(body, "valid")).thenReturn(true);
        long publicationsBefore = eventPublicationCount();

        paymentService.handleWebhook(body, "valid", "late-repeat-event");
        paymentService.handleWebhook(body, "valid", "late-repeat-event");

        assertThat(orderRepository.findById(order.getId()).orElseThrow().getStatus().name()).isEqualTo("CANCELLED");
        assertThat(paymentRepository.findById(payment.getId()).orElseThrow().getStatus())
                .isEqualTo(PaymentStatus.CAPTURED_REQUIRES_RECONCILIATION);
        assertThat(eventPublicationCount()).isEqualTo(publicationsBefore);
    }

    @Test
    void concurrentDuplicateDeliveryRegistersOnlyOneInboxEvent() throws Exception {
        PaymentFixture fixture = pendingPayment("concurrent-duplicate");
        byte[] body = capturedBody(fixture.razorpayOrderId(), "concurrent-pay");
        when(paymentGateway.verifyWebhookSignature(body, "valid")).thenReturn(true);
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch go = new CountDownLatch(1);
        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            Future<?> first = executor.submit(() -> invokeAfter(ready, go, body, "valid", "concurrent-event"));
            Future<?> second = executor.submit(() -> invokeAfter(ready, go, body, "valid", "concurrent-event"));
            ready.await();
            go.countDown();
            first.get();
            second.get();
        } finally {
            executor.shutdownNow();
        }

        assertThat(paymentRepository.findById(fixture.payment().getId()).orElseThrow().getStatus())
                .isEqualTo(PaymentStatus.CAPTURED);
        assertThat(processedEventCount("concurrent-event")).isEqualTo(1);
        assertThat(eventPublicationCount()).isEqualTo(1);
    }

    @Test
    void failedEventThenCapturePreservesCancellationAndReconcilesLateCapture() {
        PaymentFixture fixture = pendingPayment("failed-then-captured");
        byte[] failed = failedBody(fixture.razorpayOrderId(), "failed-pay");
        byte[] captured = capturedBody(fixture.razorpayOrderId(), "captured-pay");
        when(paymentGateway.verifyWebhookSignature(failed, "valid")).thenReturn(true);
        when(paymentGateway.verifyWebhookSignature(captured, "valid")).thenReturn(true);

        paymentService.handleWebhook(failed, "valid", "failed-event");
        paymentService.handleWebhook(captured, "valid", "captured-event");

        assertThat(orderRepository.findById(fixture.order().getId()).orElseThrow().getStatus().name())
                .isEqualTo("CANCELLED");
        assertThat(paymentRepository.findById(fixture.payment().getId()).orElseThrow().getStatus())
                .isEqualTo(PaymentStatus.CAPTURED_REQUIRES_RECONCILIATION);
        assertThat(processedEventCount()).isEqualTo(2);
        assertThat(eventPublicationCount()).isZero();
    }

    @Test
    void capturedEventThenDifferentFailedEventCannotOverwriteCapturedState() {
        PaymentFixture fixture = pendingPayment("captured-then-failed");
        byte[] captured = capturedBody(fixture.razorpayOrderId(), "captured-pay");
        byte[] failed = failedBody(fixture.razorpayOrderId(), "failed-pay");
        when(paymentGateway.verifyWebhookSignature(captured, "valid")).thenReturn(true);
        when(paymentGateway.verifyWebhookSignature(failed, "valid")).thenReturn(true);

        paymentService.handleWebhook(captured, "valid", "captured-event");
        paymentService.handleWebhook(failed, "valid", "failed-event");

        assertThat(orderRepository.findById(fixture.order().getId()).orElseThrow().getStatus().name())
                .isEqualTo("PAID");
        assertThat(paymentRepository.findById(fixture.payment().getId()).orElseThrow().getStatus())
                .isEqualTo(PaymentStatus.CAPTURED);
        assertThat(processedEventCount()).isEqualTo(2);
        assertThat(eventPublicationCount()).isEqualTo(1);
    }

    @Test
    void repeatedFailedEventsDoNotReleaseOrCancelTwice() {
        PaymentFixture fixture = pendingPayment("repeated-failed");
        byte[] first = failedBody(fixture.razorpayOrderId(), "failed-pay-1");
        byte[] second = failedBody(fixture.razorpayOrderId(), "failed-pay-2");
        when(paymentGateway.verifyWebhookSignature(first, "valid")).thenReturn(true);
        when(paymentGateway.verifyWebhookSignature(second, "valid")).thenReturn(true);

        paymentService.handleWebhook(first, "valid", "failed-event-1");
        paymentService.handleWebhook(second, "valid", "failed-event-2");

        assertThat(orderRepository.findById(fixture.order().getId()).orElseThrow().getStatus().name())
                .isEqualTo("CANCELLED");
        assertThat(paymentRepository.findById(fixture.payment().getId()).orElseThrow().getStatus())
                .isEqualTo(PaymentStatus.FAILED);
        assertThat(processedEventCount()).isEqualTo(2);
        assertThat(eventPublicationCount()).isZero();
    }

    @Test
    void rolledBackRegistrationCanBeRetriedWithTheSameEventId() {
        PaymentFixture fixture = pendingPayment("retry-after-rollback");
        byte[] invalidAmount = ("{\"event\":\"payment.captured\",\"payload\":{\"payment\":{\"entity\":{"
                + "\"order_id\":\"" + fixture.razorpayOrderId() + "\",\"id\":\"retry-pay\",\"amount\":1999}}}}")
                .getBytes(StandardCharsets.UTF_8);
        byte[] validAmount = capturedBody(fixture.razorpayOrderId(), "retry-pay");
        when(paymentGateway.verifyWebhookSignature(invalidAmount, "valid")).thenReturn(true);
        when(paymentGateway.verifyWebhookSignature(validAmount, "valid")).thenReturn(true);

        assertThatThrownBy(() -> paymentService.handleWebhook(invalidAmount, "valid", "retry-event"))
                .isInstanceOf(com.ramaking.demo.common.exception.BadRequestException.class);
        assertThat(processedEventCount()).isZero();

        paymentService.handleWebhook(validAmount, "valid", "retry-event");

        assertThat(processedEventCount("retry-event")).isEqualTo(1);
        assertThat(paymentRepository.findById(fixture.payment().getId()).orElseThrow().getStatus())
                .isEqualTo(PaymentStatus.CAPTURED);
    }

    @Test
    void unexpectedRegistrationFailureIsNotClassifiedAsDuplicateAndCanBeRetried() {
        PaymentFixture fixture = pendingPayment("registration-failure");
        byte[] body = capturedBody(fixture.razorpayOrderId(), "registration-pay");
        when(paymentGateway.verifyWebhookSignature(body, "valid")).thenReturn(true);
        String eventId = "transient-registration-failure";
        doThrow(new org.springframework.dao.DataAccessResourceFailureException("simulated database outage"))
                .when(webhookEventRepository)
                .registerIfNew(any(), eq("RAZORPAY"), eq(eventId), any(), eq("payment.captured"), any());

        assertThatThrownBy(() -> paymentService.handleWebhook(body, "valid", eventId))
                .isInstanceOf(org.springframework.dao.DataAccessResourceFailureException.class);
        assertThat(processedEventCount()).isZero();
        assertThat(paymentRepository.findById(fixture.payment().getId()).orElseThrow().getStatus())
                .isEqualTo(PaymentStatus.CREATED);
        assertThat(orderRepository.findById(fixture.order().getId()).orElseThrow().getStatus().name())
                .isEqualTo("PENDING_PAYMENT");

        reset(webhookEventRepository);
        paymentService.handleWebhook(body, "valid", eventId);

        assertThat(processedEventCount(eventId)).isEqualTo(1);
        assertThat(paymentRepository.findById(fixture.payment().getId()).orElseThrow().getStatus())
                .isEqualTo(PaymentStatus.CAPTURED);
    }

    private PaymentFixture pendingPayment(String key) {
        UUID customerId = UUID.randomUUID();
        Customer customer = new Customer("Webhook Customer", key + "-" + customerId + "@example.test", "hash", "Address");
        customer.setId(customerId);
        customerRepository.save(customer);
        Order order = orderRepository.save(new Order(customerId, 2_000L, "Address", key + "-idem"));
        Payment payment = new Payment(order, 2_000L);
        String razorpayOrderId = key + "-order";
        payment.setRazorpayOrderId(razorpayOrderId);
        paymentRepository.save(payment);
        return new PaymentFixture(order, payment, razorpayOrderId);
    }

    private void invokeAfter(CountDownLatch ready, CountDownLatch go, byte[] body,
                             String signature, String eventId) {
        ready.countDown();
        try {
            go.await();
            paymentService.handleWebhook(body, signature, eventId);
        } catch (Exception ex) {
            throw new RuntimeException(ex);
        }
    }

    private static byte[] failedBody(String orderId, String paymentId) {
        return ("{\"event\":\"payment.failed\",\"payload\":{\"payment\":{\"entity\":{"
                + "\"order_id\":\"" + orderId + "\",\"id\":\"" + paymentId + "\",\"amount\":2000}}}}")
                .getBytes(StandardCharsets.UTF_8);
    }

    private record PaymentFixture(Order order, Payment payment, String razorpayOrderId) {
    }

    private static byte[] capturedBody(String orderId, String paymentId) {
        return ("{\"event\":\"payment.captured\",\"payload\":{\"payment\":{\"entity\":{"
                + "\"order_id\":\"" + orderId + "\",\"id\":\"" + paymentId + "\",\"amount\":2000}}}}")
                .getBytes(StandardCharsets.UTF_8);
    }

    private long eventPublicationCount() {
        return jdbcTemplate.queryForObject("SELECT COUNT(*) FROM event_publication", Long.class)
                + jdbcTemplate.queryForObject("SELECT COUNT(*) FROM event_publication_archive", Long.class);
    }

    @Test
    void rejectsInvalidHmacBeforeDeserialization() {
        byte[] body = "not-json".getBytes(StandardCharsets.UTF_8);
        when(paymentGateway.verifyWebhookSignature(body, "bad")).thenReturn(false);

        assertThatThrownBy(() -> paymentService.handleWebhook(body, "bad", "evt-bad"))
                .isInstanceOf(com.ramaking.demo.common.exception.UnauthorizedException.class);
        verify(paymentGateway).verifyWebhookSignature(body, "bad");
        assertThat(processedEventCount()).isZero();
    }

    private long processedEventCount() {
        return jdbcTemplate.queryForObject("SELECT COUNT(*) FROM processed_webhook_events", Long.class);
    }

    private long processedEventCount(String eventId) {
        return jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM processed_webhook_events WHERE provider = 'RAZORPAY' AND event_id = ?",
                Long.class, eventId);
    }
}
