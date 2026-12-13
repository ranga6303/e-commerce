package com.ramaking.demo.integration.razorpay;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.ramaking.demo.TestcontainersConfig;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;

import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest
@ActiveProfiles("test")
@Import(TestcontainersConfig.class)
class RazorpayAdapterResilienceIT {

    private static final WireMockServer wireMock = new WireMockServer(0);

    static {
        wireMock.start();
    }

    @Autowired PaymentGateway paymentGateway;
    @Autowired CircuitBreakerRegistry circuitBreakerRegistry;

    @DynamicPropertySource
    static void containerProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> { TestcontainersConfig.MYSQL.start(); return TestcontainersConfig.MYSQL.getJdbcUrl(); });
        registry.add("spring.datasource.username", () -> TestcontainersConfig.MYSQL.getUsername());
        registry.add("spring.datasource.password", () -> TestcontainersConfig.MYSQL.getPassword());
        registry.add("spring.data.redis.host", () -> { TestcontainersConfig.REDIS.start(); return TestcontainersConfig.REDIS.getHost(); });
        registry.add("spring.data.redis.port", () -> TestcontainersConfig.REDIS.getFirstMappedPort());
        registry.add("app.razorpay.api-url", wireMock::baseUrl);
        registry.add("app.razorpay.operation-timeout", () -> "1s");
        registry.add("app.razorpay.retry-max-attempts", () -> "1");
        registry.add("app.razorpay.retry-wait-duration", () -> "20ms");
        registry.add("app.razorpay.checkout-grace-period", () -> "50ms");
        registry.add("app.razorpay.http-connect-timeout", () -> "200ms");
        registry.add("app.razorpay.http-read-timeout", () -> "300ms");
        registry.add("resilience4j.circuitbreaker.instances.razorpay.minimum-number-of-calls", () -> "4");
        registry.add("resilience4j.circuitbreaker.instances.razorpay.failure-rate-threshold", () -> "100");
    }

    @AfterAll
    static void stopWireMock() {
        wireMock.stop();
    }

    @BeforeEach
    void reset() {
        wireMock.resetAll();
        circuitBreakerRegistry.circuitBreaker("razorpay").reset();
    }

    @Test
    void retryExhaustionIsBoundedAndDoesNotRetryAmbiguousTransportFailures() throws Exception {
        wireMock.stubFor(post(urlEqualTo("/v1/orders"))
                .willReturn(aResponse().withStatus(500).withBody("server failure")));

        CompletableFuture<PaymentGateway.GatewayOrder> result = paymentGateway
                .createGatewayOrder(2_000L, UUID.randomUUID());

        assertThatThrownBy(() -> result.get(5, TimeUnit.SECONDS))
                .isInstanceOf(ExecutionException.class);
        wireMock.verify(1, postRequestedFor(urlEqualTo("/v1/orders")));
    }

    @Test
    void gatewayRateLimitIsAConfirmedRejectionAndMalformedSuccessIsNotAccepted() throws Exception {
        wireMock.stubFor(post(urlEqualTo("/v1/orders"))
                .willReturn(aResponse().withStatus(429).withBody("rate limited")));

        CompletableFuture<PaymentGateway.GatewayOrder> rateLimited = paymentGateway
                .createGatewayOrder(2_000L, UUID.randomUUID());
        assertThatThrownBy(() -> rateLimited.get(3, TimeUnit.SECONDS))
                .hasCauseInstanceOf(PaymentGateway.GatewayRejectedException.class);

        wireMock.resetAll();
        wireMock.stubFor(post(urlEqualTo("/v1/orders"))
                .willReturn(aResponse().withStatus(200).withBody("{\"unexpected\":true}")));

        CompletableFuture<PaymentGateway.GatewayOrder> malformed = paymentGateway
                .createGatewayOrder(2_000L, UUID.randomUUID());
        assertThatThrownBy(() -> malformed.get(3, TimeUnit.SECONDS))
                .hasCauseInstanceOf(org.json.JSONException.class);
    }

    @Test
    void ambiguousTimeoutUsesOneAttemptAndARecoveredSubsequentCallCanSucceed() throws Exception {
        wireMock.stubFor(post(urlEqualTo("/v1/orders"))
                .willReturn(aResponse().withFixedDelay(1_000).withStatus(200)
                        .withBody("{\"id\":\"late-order\"}")));

        CompletableFuture<PaymentGateway.GatewayOrder> timedOut = paymentGateway
                .createGatewayOrder(2_000L, UUID.randomUUID());
        assertThatThrownBy(() -> timedOut.get(3, TimeUnit.SECONDS))
                .isInstanceOf(ExecutionException.class);
        wireMock.verify(1, postRequestedFor(urlEqualTo("/v1/orders")));

        wireMock.resetAll();
        wireMock.stubFor(post(urlEqualTo("/v1/orders"))
                .willReturn(aResponse().withStatus(200).withBody("{\"id\":\"recovered-order\"}")));
        PaymentGateway.GatewayOrder recovered = paymentGateway
                .createGatewayOrder(2_000L, UUID.randomUUID())
                .get(3, TimeUnit.SECONDS);

        assertThat(recovered.id()).isEqualTo("recovered-order");
        wireMock.verify(1, postRequestedFor(urlEqualTo("/v1/orders")));
    }

    @Test
    void circuitBreakerRejectsCallsAfterTheFailureWindowOpens() throws Exception {
        wireMock.stubFor(post(urlEqualTo("/v1/orders"))
                .willReturn(aResponse().withStatus(500).withBody("server failure")));

        for (int call = 0; call < 4; call++) {
            CompletableFuture<PaymentGateway.GatewayOrder> failed = paymentGateway
                    .createGatewayOrder(2_000L, UUID.randomUUID());
            assertThatThrownBy(() -> failed.get(5, TimeUnit.SECONDS))
                    .isInstanceOf(ExecutionException.class);
        }

        CompletableFuture<PaymentGateway.GatewayOrder> rejected = paymentGateway
                .createGatewayOrder(2_000L, UUID.randomUUID());
        assertThatThrownBy(() -> rejected.get(2, TimeUnit.SECONDS))
                .hasRootCauseInstanceOf(CallNotPermittedException.class);
    }
}
