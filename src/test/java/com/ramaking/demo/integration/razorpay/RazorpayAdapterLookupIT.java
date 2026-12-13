package com.ramaking.demo.integration.razorpay;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.ramaking.demo.TestcontainersConfig;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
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
import java.util.concurrent.CompletionException;

import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest
@ActiveProfiles("test")
@Import(TestcontainersConfig.class)
class RazorpayAdapterLookupIT {

    private static final WireMockServer wireMock = new WireMockServer(0);

    static {
        wireMock.start();
    }

    @Autowired PaymentGateway paymentGateway;
    @Autowired RazorpayProperties razorpayProperties;
    @Autowired CircuitBreakerRegistry circuitBreakerRegistry;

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
        registry.add("app.razorpay.api-url", wireMock::baseUrl);
        registry.add("app.razorpay.operation-timeout", () -> "1s");
        registry.add("app.razorpay.retry-max-attempts", () -> "1");
        registry.add("app.razorpay.http-connect-timeout", () -> "200ms");
        registry.add("app.razorpay.http-read-timeout", () -> "300ms");
        registry.add("resilience4j.circuitbreaker.instances.razorpay.minimum-number-of-calls", () -> "10");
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
    void findsOrderByStableReceipt() throws Exception {
        wireMock.stubFor(get(urlPathEqualTo("/v1/orders"))
                .willReturn(okJson("{\"items\":[{\"id\":\"order_1\",\"amount\":2000,"
                        + "\"currency\":\"INR\",\"receipt\":\"stable-receipt\"}]}")));

        PaymentGateway.GatewayOrderLookup lookup = paymentGateway
                .findGatewayOrderByReceipt("stable-receipt").get();

        assertThat(lookup.order()).contains(new PaymentGateway.GatewayOrder("order_1", 2000, "INR"));
        assertThat(lookup.authoritativeAbsence()).isFalse();
        wireMock.verify(getRequestedFor(urlPathEqualTo("/v1/orders"))
                .withQueryParam("count", equalTo("100")));
    }

    @Test
    void emptyAndNonMatchingListsRemainInconclusive() throws Exception {
        wireMock.stubFor(get(urlPathEqualTo("/v1/orders"))
                .willReturn(okJson("{\"items\":[]}")));
        PaymentGateway.GatewayOrderLookup empty = paymentGateway.findGatewayOrderByReceipt("receipt").get();
        assertThat(empty.order()).isEmpty();
        assertThat(empty.authoritativeAbsence()).isFalse();

        wireMock.resetAll();
        wireMock.stubFor(get(urlPathEqualTo("/v1/orders"))
                .willReturn(okJson("{\"items\":[{\"id\":\"other\",\"amount\":2000,"
                        + "\"receipt\":\"other-receipt\"}]}")));
        PaymentGateway.GatewayOrderLookup nonMatching = paymentGateway
                .findGatewayOrderByReceipt("receipt").get();
        assertThat(nonMatching.order()).isEmpty();
        assertThat(nonMatching.authoritativeAbsence()).isFalse();
    }

    @Test
    void paginatedOrIncompleteResultsCannotProveAbsence() throws Exception {
        wireMock.stubFor(get(urlPathEqualTo("/v1/orders"))
                .willReturn(okJson("{\"items\":[{\"id\":\"other\",\"amount\":2000,"
                        + "\"receipt\":\"other\"}],\"has_more\":true}")));
        PaymentGateway.GatewayOrderLookup paginated = paymentGateway
                .findGatewayOrderByReceipt("missing").get();
        assertThat(paginated.order()).isEmpty();
        assertThat(paginated.authoritativeAbsence()).isFalse();

        wireMock.resetAll();
        wireMock.stubFor(get(urlPathEqualTo("/v1/orders"))
                .willReturn(okJson("{\"items\":[{\"receipt\":\"receipt\",\"currency\":\"INR\"}]}")));
        PaymentGateway.GatewayOrderLookup incomplete = paymentGateway
                .findGatewayOrderByReceipt("receipt").get();
        assertThat(incomplete.order()).isEmpty();
        assertThat(incomplete.authoritativeAbsence()).isFalse();
    }

    @Test
    void multipleMatchesReturnAValidMatch() throws Exception {
        wireMock.stubFor(get(urlPathEqualTo("/v1/orders"))
                .willReturn(okJson("{\"items\":["
                        + "{\"id\":\"order_first\",\"amount\":2000,\"receipt\":\"same\"},"
                        + "{\"id\":\"order_second\",\"amount\":2000,\"receipt\":\"same\"}]}")));

        PaymentGateway.GatewayOrderLookup lookup = paymentGateway.findGatewayOrderByReceipt("same").get();

        assertThat(lookup.order()).contains(new PaymentGateway.GatewayOrder("order_first", 2000, "INR"));
        assertThat(lookup.authoritativeAbsence()).isFalse();
    }

    @Test
    void malformedResponsesAreFailuresNotAuthoritativeAbsence() {
        wireMock.stubFor(get(urlPathEqualTo("/v1/orders"))
                .willReturn(okJson("{not-json")));

        assertThatThrownBy(() -> paymentGateway.findGatewayOrderByReceipt("receipt").join())
                .isInstanceOf(CompletionException.class)
                .hasCauseInstanceOf(PaymentGateway.GatewayLookupUnavailableException.class);
    }

    @Test
    void gatewayHttpErrorsAndReadTimeoutsAreUnavailable() {
        wireMock.stubFor(get(urlPathEqualTo("/v1/orders"))
                .willReturn(aResponse().withStatus(400).withBody("bad request")));
        assertThatThrownBy(() -> paymentGateway.findGatewayOrderByReceipt("receipt").join())
                .hasCauseInstanceOf(PaymentGateway.GatewayLookupUnavailableException.class);

        wireMock.resetAll();
        wireMock.stubFor(get(urlPathEqualTo("/v1/orders"))
                .willReturn(aResponse().withStatus(503).withBody("unavailable")));
        assertThatThrownBy(() -> paymentGateway.findGatewayOrderByReceipt("receipt").join())
                .hasCauseInstanceOf(PaymentGateway.GatewayLookupUnavailableException.class);

        wireMock.resetAll();
        wireMock.stubFor(get(urlPathEqualTo("/v1/orders"))
                .willReturn(aResponse().withFixedDelay(800).withStatus(200).withBody("{}")));
        assertThatThrownBy(() -> paymentGateway.findGatewayOrderByReceipt("receipt").join())
                .isInstanceOf(CompletionException.class);
    }

    @Test
    void connectionFailureIsUnavailableAndNeverAuthoritativeAbsence() {
        String originalApiUrl = razorpayProperties.getApiUrl();
        razorpayProperties.setApiUrl("http://127.0.0.1:1");
        try {
            PaymentGateway unavailableGateway = new RazorpayAdapter(razorpayProperties);
            assertThatThrownBy(() -> unavailableGateway.findGatewayOrderByReceipt("receipt").join())
                    .isInstanceOf(CompletionException.class)
                    .hasCauseInstanceOf(PaymentGateway.GatewayLookupUnavailableException.class);
        } finally {
            razorpayProperties.setApiUrl(originalApiUrl);
        }
    }

    @Test
    void orderCreationPropagatesReceiptAmountAndCurrency() throws Exception {
        UUID orderId = UUID.randomUUID();
        wireMock.stubFor(post(urlEqualTo("/v1/orders"))
                .willReturn(okJson("{\"id\":\"order_created\"}")));

        PaymentGateway.GatewayOrder order = paymentGateway.createGatewayOrder(2750, orderId).get();

        assertThat(order).isEqualTo(new PaymentGateway.GatewayOrder("order_created", 2750, "INR"));
        wireMock.verify(postRequestedFor(urlEqualTo("/v1/orders"))
                .withRequestBody(matchingJsonPath("$.amount", equalTo("2750")))
                .withRequestBody(matchingJsonPath("$.currency", equalTo("INR")))
                .withRequestBody(matchingJsonPath("$.receipt", equalTo(orderId.toString()))));
    }
}
