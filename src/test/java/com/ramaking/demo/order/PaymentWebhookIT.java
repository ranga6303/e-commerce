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
import com.ramaking.demo.order.internal.service.PaymentService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.nio.charset.StandardCharsets;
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
    @MockBean PaymentGateway paymentGateway;

    @BeforeEach
    void clean() {
        paymentRepository.deleteAll();
        orderRepository.deleteAll();
        customerRepository.deleteAll();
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
    }

    @Test
    void rejectsInvalidHmacBeforeDeserialization() {
        byte[] body = "not-json".getBytes(StandardCharsets.UTF_8);
        when(paymentGateway.verifyWebhookSignature(body, "bad")).thenReturn(false);

        assertThatThrownBy(() -> paymentService.handleWebhook(body, "bad", "evt-bad"))
                .isInstanceOf(com.ramaking.demo.common.exception.UnauthorizedException.class);
        verify(paymentGateway).verifyWebhookSignature(body, "bad");
    }
}
