package com.ramaking.demo.order;

import com.ramaking.demo.TestcontainersConfig;
import com.ramaking.demo.customer.internal.entity.Customer;
import com.ramaking.demo.customer.internal.repository.CustomerRepository;
import com.ramaking.demo.integration.razorpay.RazorpayProperties;
import com.ramaking.demo.order.internal.entity.Order;
import com.ramaking.demo.order.internal.entity.Payment;
import com.ramaking.demo.order.internal.entity.PaymentStatus;
import com.ramaking.demo.order.internal.repository.OrderRepository;
import com.ramaking.demo.order.internal.repository.PaymentRepository;
import com.ramaking.demo.order.internal.repository.ProcessedWebhookEventRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.SpyBean;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.reset;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(TestcontainersConfig.class)
class PaymentWebhookHttpIT {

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

    @Autowired MockMvc mockMvc;
    @Autowired CustomerRepository customerRepository;
    @Autowired OrderRepository orderRepository;
    @Autowired PaymentRepository paymentRepository;
    @Autowired JdbcTemplate jdbcTemplate;
    @Autowired RazorpayProperties razorpayProperties;
    @SpyBean ProcessedWebhookEventRepository webhookEventRepository;

    @BeforeEach
    void clean() {
        com.ramaking.demo.TestDatabaseCleaner.clean(jdbcTemplate);
        reset(webhookEventRepository);
    }

    @Test
    void validCapturedWebhookIsAcceptedAndPersisted() throws Exception {
        Fixture fixture = fixture("http-captured");

        mockMvc.perform(webhook(capturedBody(fixture.gatewayOrderId(), "pay_http"), "captured-http"))
                .andExpect(status().isOk())
                .andExpect(content().string(""));

        assertThat(paymentRepository.findById(fixture.paymentId()).orElseThrow().getStatus())
                .isEqualTo(PaymentStatus.CAPTURED);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT processing_outcome FROM processed_webhook_events WHERE event_id = ?",
                String.class, "captured-http")).isEqualTo("CAPTURED");
    }

    @Test
    void validFailedWebhookIsAcceptedAndCancelsPendingOrder() throws Exception {
        Fixture fixture = fixture("http-failed");

        mockMvc.perform(webhook(failedBody(fixture.gatewayOrderId(), "pay_failed"), "failed-http"))
                .andExpect(status().isOk());

        assertThat(orderRepository.findById(fixture.orderId()).orElseThrow().getStatus().name())
                .isEqualTo("CANCELLED");
        assertThat(paymentRepository.findById(fixture.paymentId()).orElseThrow().getStatus())
                .isEqualTo(PaymentStatus.FAILED);
    }

    @Test
    void webhookIsPublicButSignatureAndRequiredHeadersAreStillEnforced() throws Exception {
        byte[] body = capturedBody("unknown-gateway-order", "pay-public");

        mockMvc.perform(post("/api/v1/webhooks/razorpay")
                        .header("x-razorpay-event-id", "missing-signature")
                        .contentType("application/json")
                        .content(body))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("MISSING_HEADER"));

        mockMvc.perform(webhookWithSignature(body, "invalid-signature", "invalid"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHORIZED"))
                .andExpect(jsonPath("$.traceId").isString());

        mockMvc.perform(webhookWithSignature(body, "zz-not-hex", "zz-not-hex"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));

        mockMvc.perform(post("/api/v1/webhooks/razorpay")
                        .header("X-Razorpay-Signature", sign(body))
                        .contentType("application/json")
                        .content(body))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("MISSING_HEADER"));
    }

    @Test
    void malformedAndIncompleteSignedRequestsDoNotPersistEvents() throws Exception {
        Fixture fixture = fixture("http-invalid");
        byte[] malformed = "{not-json".getBytes(StandardCharsets.UTF_8);
        mockMvc.perform(webhook(malformed, "malformed-http"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_WEBHOOK"));

        byte[] missingPaymentId = ("{\"event\":\"payment.captured\",\"payload\":{\"payment\":{\"entity\":"
                + "{\"order_id\":\"" + fixture.gatewayOrderId() + "\",\"amount\":2000}}}}")
                .getBytes(StandardCharsets.UTF_8);
        mockMvc.perform(webhook(missingPaymentId, "missing-field-http"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_WEBHOOK"));

        assertThat(processedEventCount()).isZero();
        assertThat(paymentRepository.findById(fixture.paymentId()).orElseThrow().getStatus())
                .isEqualTo(PaymentStatus.CREATED);
    }

    @Test
    void unknownOrderReturnsProblemDetailWithoutPersistence() throws Exception {
        mockMvc.perform(webhook(capturedBody("unknown-gateway-order", "unknown-pay"), "unknown-http"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("NOT_FOUND"))
                .andExpect(jsonPath("$.traceId").isString());

        assertThat(processedEventCount()).isZero();
    }

    @Test
    void unsupportedEventIsAcknowledgedAndDurablyRecordedAsIgnored() throws Exception {
        Fixture fixture = fixture("http-unsupported");
        byte[] body = body("payment.authorized", fixture.gatewayOrderId(), "pay-unsupported", 2000);

        mockMvc.perform(webhook(body, "unsupported-http"))
                .andExpect(status().isOk());

        assertThat(jdbcTemplate.queryForObject(
                "SELECT processing_outcome FROM processed_webhook_events WHERE event_id = ?",
                String.class, "unsupported-http")).isEqualTo("IGNORED_UNSUPPORTED_EVENT");
        assertThat(paymentRepository.findById(fixture.paymentId()).orElseThrow().getStatus())
                .isEqualTo(PaymentStatus.CREATED);
    }

    @Test
    void duplicateDeliveryReturns200AndPublishesOnlyOnce() throws Exception {
        Fixture fixture = fixture("http-duplicate");
        byte[] body = capturedBody(fixture.gatewayOrderId(), "pay-duplicate");

        mockMvc.perform(webhook(body, "duplicate-http"))
                .andExpect(status().isOk());
        mockMvc.perform(webhook(body, "duplicate-http"))
                .andExpect(status().isOk());

        assertThat(processedEventCount("duplicate-http")).isEqualTo(1);
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM event_publication", Long.class))
                .isEqualTo(1);
    }

    @Test
    void persistenceFailureIsNotAcknowledgedAndSameEventCanRetry() throws Exception {
        Fixture fixture = fixture("http-persistence-failure");
        byte[] body = capturedBody(fixture.gatewayOrderId(), "pay-retry");
        doThrow(new DataAccessResourceFailureException("simulated persistence outage"))
                .when(webhookEventRepository)
                .registerIfNew(any(), eq("RAZORPAY"), eq("persistence-failure-http"), any(),
                        eq("payment.captured"), any());

        assertThatThrownBy(() -> mockMvc.perform(webhook(body, "persistence-failure-http")))
                .hasCauseInstanceOf(DataAccessResourceFailureException.class);

        assertThat(processedEventCount()).isZero();
        assertThat(paymentRepository.findById(fixture.paymentId()).orElseThrow().getStatus())
                .isEqualTo(PaymentStatus.CREATED);

        reset(webhookEventRepository);
        mockMvc.perform(webhook(body, "persistence-failure-http"))
                .andExpect(status().isOk());
        assertThat(processedEventCount("persistence-failure-http")).isEqualTo(1);
    }

    private Fixture fixture(String key) {
        UUID customerId = UUID.randomUUID();
        Customer customer = new Customer("Webhook HTTP Customer", key + "-" + customerId + "@example.test",
                "hash", "Address");
        customer.setId(customerId);
        customerRepository.save(customer);
        Order order = orderRepository.save(new Order(customerId, 2_000L, "Address", key + "-idem"));
        Payment payment = new Payment(order, 2_000L);
        payment.setRazorpayOrderId(key + "-gateway-order");
        paymentRepository.save(payment);
        return new Fixture(order.getId(), payment.getId(), key + "-gateway-order");
    }

    private org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder webhook(byte[] body,
                                                                                                  String eventId) {
        return webhookWithSignature(body, eventId, sign(body));
    }

    private org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder webhookWithSignature(
            byte[] body, String eventId, String signature) {
        return post("/api/v1/webhooks/razorpay")
                .header("X-Razorpay-Signature", signature)
                .header("x-razorpay-event-id", eventId)
                .contentType("application/json")
                .content(body);
    }

    private String sign(byte[] body) {
        try {
            var mac = javax.crypto.Mac.getInstance("HmacSHA256");
            mac.init(new javax.crypto.spec.SecretKeySpec(
                    razorpayProperties.getWebhookSecret().getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal(body));
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }

    private static byte[] capturedBody(String gatewayOrderId, String paymentId) {
        return body("payment.captured", gatewayOrderId, paymentId, 2000);
    }

    private static byte[] failedBody(String gatewayOrderId, String paymentId) {
        return body("payment.failed", gatewayOrderId, paymentId, 2000);
    }

    private static byte[] body(String event, String gatewayOrderId, String paymentId, long amount) {
        return ("{\"event\":\"" + event + "\",\"payload\":{\"payment\":{\"entity\":{"
                + "\"order_id\":\"" + gatewayOrderId + "\",\"id\":\"" + paymentId + "\",\"amount\":"
                + amount + "}}}}")
                .getBytes(StandardCharsets.UTF_8);
    }

    private long processedEventCount() {
        return jdbcTemplate.queryForObject("SELECT COUNT(*) FROM processed_webhook_events", Long.class);
    }

    private long processedEventCount(String eventId) {
        return jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM processed_webhook_events WHERE provider = 'RAZORPAY' AND event_id = ?",
                Long.class, eventId);
    }

    private record Fixture(UUID orderId, UUID paymentId, String gatewayOrderId) {
    }
}
