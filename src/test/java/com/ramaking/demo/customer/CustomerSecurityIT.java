package com.ramaking.demo.customer;

import com.ramaking.demo.TestcontainersConfig;
import com.ramaking.demo.cart.internal.entity.ShoppingCart;
import com.ramaking.demo.cart.internal.repository.ShoppingCartRepository;
import com.ramaking.demo.catalog.internal.entity.Product;
import com.ramaking.demo.catalog.internal.repository.ProductRepository;
import com.ramaking.demo.customer.internal.entity.Customer;
import com.ramaking.demo.customer.internal.repository.CustomerRepository;
import com.ramaking.demo.common.security.JwtTokenProvider;
import com.ramaking.demo.common.security.JwtProperties;
import com.ramaking.demo.customer.internal.service.EmailBodyProtector;
import com.ramaking.demo.integration.razorpay.PaymentGateway;
import com.ramaking.demo.order.internal.entity.Order;
import com.ramaking.demo.order.internal.repository.OrderRepository;
import com.ramaking.demo.order.internal.repository.PaymentRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Date;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import jakarta.servlet.http.Cookie;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.when;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(TestcontainersConfig.class)
class CustomerSecurityIT {

    @Autowired MockMvc mockMvc;
    @Autowired CustomerRepository customerRepository;
    @Autowired ProductRepository productRepository;
    @Autowired ShoppingCartRepository shoppingCartRepository;
    @Autowired OrderRepository orderRepository;
    @Autowired PaymentRepository paymentRepository;
    @Autowired JdbcTemplate jdbcTemplate;
    @Autowired PasswordEncoder passwordEncoder;
    @Autowired JwtTokenProvider jwtTokenProvider;
    @Autowired JwtProperties jwtProperties;
    @Autowired ObjectMapper objectMapper;

    @MockBean PaymentGateway paymentGateway;

    private Customer customerA;
    private Customer customerB;
    private Product product;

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

    @BeforeEach
    void setUp() {
        com.ramaking.demo.TestDatabaseCleaner.clean(jdbcTemplate);
        reset(paymentGateway);

        customerA = saveCustomer("customer-a@example.test", "password-a");
        customerB = saveCustomer("customer-b@example.test", "password-b");
        product = new Product("Security Product", "Fixture", 1_000L, 20, true);
        product.setId(UUID.randomUUID());
        productRepository.save(product);
    }

    @Test
    void successfulLoginReturnsJwtAndAuthenticatesProtectedEndpoint() throws Exception {
        String body = mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(APPLICATION_JSON)
                        .header("X-Trace-Id", "trace-login-success")
                        .content("{\"email\":\"CUSTOMER-A@EXAMPLE.TEST\",\"password\":\"password-a\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.token").isString())
                .andExpect(jsonPath("$.customerId").value(customerA.getId().toString()))
                .andReturn().getResponse().getContentAsString();

        String token = objectMapper.readTree(body).get("token").asText();
        mockMvc.perform(get("/api/v1/cart").header("Authorization", "Bearer " + token))
                .andExpect(status().isOk());
    }

    @Test
    void registrationVerificationRefreshRotationAndLogoutAreEnforced() throws Exception {
        String email = "new-" + UUID.randomUUID() + "@example.test";
        String registration = mockMvc.perform(post("/api/v1/auth/register")
                        .contentType(APPLICATION_JSON)
                        .content("{\"name\":\"New Customer\",\"email\":\"" + email
                                + "\",\"password\":\"password123\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.verificationRequired").value(true))
                .andReturn().getResponse().getContentAsString();
        UUID customerId = UUID.fromString(objectMapper.readTree(registration).get("customerId").asText());

        mockMvc.perform(post("/api/v1/auth/login").contentType(APPLICATION_JSON)
                        .content("{\"email\":\"" + email + "\",\"password\":\"password123\"}"))
                .andExpect(status().isUnauthorized());

        String link = jdbcTemplate.queryForObject(
                "SELECT body FROM email_outbox WHERE recipient = ? ORDER BY created_at DESC LIMIT 1",
                String.class, email);
        String message = new EmailBodyProtector("test-email-encryption-key-that-is-at-least-32-bytes-long").decrypt(link);
        String verificationToken = message.substring(message.indexOf("token=") + 6);
        mockMvc.perform(post("/api/v1/auth/verify-email").contentType(APPLICATION_JSON)
                        .content("{\"token\":\"" + verificationToken + "\"}"))
                .andExpect(status().isOk());

        var login = mockMvc.perform(post("/api/v1/auth/login").contentType(APPLICATION_JSON)
                        .content("{\"email\":\"" + email + "\",\"password\":\"password123\"}"))
                .andExpect(status().isOk())
                .andExpect(header().string("Set-Cookie", org.hamcrest.Matchers.containsString("HttpOnly")))
                .andReturn();
        String access = objectMapper.readTree(login.getResponse().getContentAsString()).get("token").asText();
        String refresh = login.getResponse().getCookie("refresh_token").getValue();

        var rotated = mockMvc.perform(post("/api/v1/auth/refresh").cookie(new Cookie("refresh_token", refresh)))
                .andExpect(status().isOk()).andReturn();
        String rotatedAccess = objectMapper.readTree(rotated.getResponse().getContentAsString()).get("token").asText();
        assertThat(rotatedAccess).isNotEqualTo(access);

        mockMvc.perform(post("/api/v1/auth/logout").header("Authorization", "Bearer " + rotatedAccess)
                        .cookie(new Cookie("refresh_token", rotated.getResponse().getCookie("refresh_token").getValue())))
                .andExpect(status().isOk());
        mockMvc.perform(get("/api/v1/cart").header("Authorization", "Bearer " + rotatedAccess))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(post("/api/v1/auth/refresh").cookie(new Cookie("refresh_token", refresh)))
                .andExpect(status().isUnauthorized());
        assertThat(customerRepository.findById(customerId).orElseThrow().isEmailVerified()).isTrue();
    }

    @Test
    void incorrectPasswordAndUnknownEmailAreRejectedWithoutSensitiveDetails() throws Exception {
        mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(APPLICATION_JSON)
                        .content("{\"email\":\"customer-a@example.test\",\"password\":\"wrong\"}"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHORIZED"))
                .andExpect(jsonPath("$.detail").value("Invalid email or password"))
                .andExpect(content().string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("wrong"))))
                .andExpect(content().string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("bcrypt"))));

        mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(APPLICATION_JSON)
                        .content("{\"email\":\"missing@example.test\",\"password\":\"password-a\"}"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHORIZED"))
                .andExpect(jsonPath("$.detail").value("Invalid email or password"));
    }

    @Test
    void missingAndInvalidLoginFieldsReturnValidationProblemDetails() throws Exception {
        mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(APPLICATION_JSON)
                        .header("X-Trace-Id", "trace-login-validation")
                        .content("{\"email\":\"not-an-email\",\"password\":\"\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"))
                .andExpect(jsonPath("$.traceId").isString())
                .andExpect(jsonPath("$.instance").value("/api/v1/auth/login"));
    }

    @Test
    void expiredMalformedAndWrongSignatureTokensAreRejected() throws Exception {
        String expired = Jwts.builder()
                .subject(customerA.getId().toString())
                .issuedAt(Date.from(Instant.now().minusSeconds(120)))
                .expiration(Date.from(Instant.now().minusSeconds(60)))
                .signWith(Keys.hmacShaKeyFor(jwtSecret()))
                .compact();
        String wrongSignature = Jwts.builder()
                .subject(customerA.getId().toString())
                .issuedAt(new Date())
                .expiration(Date.from(Instant.now().plusSeconds(300)))
                .signWith(Keys.hmacShaKeyFor("another-test-secret-that-is-at-least-32-bytes".getBytes(StandardCharsets.UTF_8)))
                .compact();

        assertUnauthorized(expired);
        assertUnauthorized("not.a.jwt");
        assertUnauthorized(wrongSignature);
    }

    @Test
    void missingAndInvalidBearerHeadersAreRejectedWithProblemDetails() throws Exception {
        mockMvc.perform(get("/api/v1/cart").header("X-Trace-Id", "trace-missing-auth"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHORIZED"))
                .andExpect(jsonPath("$.traceId").isString());

        mockMvc.perform(get("/api/v1/cart").header("Authorization", "Basic credentials"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));

        mockMvc.perform(get("/api/v1/cart").header("Authorization", "Bearer"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
    }

    @Test
    void customersCannotReadModifyOrRemoveAnotherCustomersCart() throws Exception {
        ShoppingCart cartB = new ShoppingCart(customerB.getId());
        cartB.addOrIncrease(product.getId(), 3);
        shoppingCartRepository.save(cartB);

        mockMvc.perform(get("/api/v1/cart").header("Authorization", bearer(customerA)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items").isEmpty());

        mockMvc.perform(post("/api/v1/cart/items")
                        .header("Authorization", bearer(customerA))
                        .contentType(APPLICATION_JSON)
                        .content("{\"productId\":\"" + product.getId() + "\",\"quantity\":1}"))
                .andExpect(status().isOk());

        mockMvc.perform(delete("/api/v1/cart/items/" + product.getId())
                        .header("Authorization", bearer(customerA)))
                .andExpect(status().isNoContent());

        assertThat(shoppingCartRepository.findByCustomerId(customerB.getId()).orElseThrow()
                .getItems().getFirst().getQuantity()).isEqualTo(3);
    }

    @Test
    void customersCannotAccessAnotherCustomersOrders() throws Exception {
        Order orderB = orderRepository.save(new Order(customerB.getId(), 1_000L, "B address", "b-order"));

        mockMvc.perform(get("/api/v1/orders").header("Authorization", bearer(customerA)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items").isEmpty())
                .andExpect(content().string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString(orderB.getId().toString()))));
    }

    @Test
    void checkoutUsesAuthenticatedCustomerIdentity() throws Exception {
        ShoppingCart cartA = new ShoppingCart(customerA.getId());
        cartA.addOrIncrease(product.getId(), 2);
        shoppingCartRepository.save(cartA);
        when(paymentGateway.createGatewayOrder(anyLong(), any()))
                .thenReturn(CompletableFuture.completedFuture(
                        new PaymentGateway.GatewayOrder("security-gateway-order", 2_000L, "INR")));

        String response = mockMvc.perform(post("/api/v1/checkout")
                        .header("Authorization", bearer(customerA))
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(APPLICATION_JSON)
                        .content("{\"shippingAddress\":\"A address\"}"))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();

        UUID orderId = UUID.fromString(objectMapper.readTree(response).get("orderId").asText());
        assertThat(orderRepository.findById(orderId).orElseThrow().getCustomerId()).isEqualTo(customerA.getId());
        assertThat(orderRepository.findByCustomerIdAndIdempotencyKey(customerB.getId(), "security-checkout"))
                .isEmpty();
    }

    @Test
    void checkoutRequiresAuthenticationBeforeReadingCheckoutRequest() throws Exception {
        mockMvc.perform(post("/api/v1/checkout")
                        .contentType(APPLICATION_JSON)
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .content("{\"shippingAddress\":\"Address\"}"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
    }

    @Test
    void checkoutRejectsMissingOrMalformedIdempotencyKeyAsProblemDetails() throws Exception {
        mockMvc.perform(post("/api/v1/checkout")
                        .header("Authorization", bearer(customerA))
                        .contentType(APPLICATION_JSON)
                        .content("{\"shippingAddress\":\"Address\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("MISSING_IDEMPOTENCY_KEY"));

        mockMvc.perform(post("/api/v1/checkout")
                        .header("Authorization", bearer(customerA))
                        .header("Idempotency-Key", "not-a-uuid")
                        .contentType(APPLICATION_JSON)
                        .content("{\"shippingAddress\":\"Address\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_IDEMPOTENCY_KEY"));
    }

    @Test
    void checkoutValidatesShippingAddressAtHttpBoundary() throws Exception {
        mockMvc.perform(post("/api/v1/checkout")
                        .header("Authorization", bearer(customerA))
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(APPLICATION_JSON)
                        .content("{\"shippingAddress\":\"\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
    }

    @Test
    void publicCatalogRemainsAccessibleWithoutAuthentication() throws Exception {
        mockMvc.perform(get("/api/v1/products"))
                .andExpect(status().isOk());
    }

    private void assertUnauthorized(String token) throws Exception {
        mockMvc.perform(get("/api/v1/cart").header("Authorization", "Bearer " + token))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
    }

    private Customer saveCustomer(String email, String password) {
        Customer customer = new Customer(email.substring(0, email.indexOf('@')), email,
                passwordEncoder.encode(password), "Address");
        customer.markEmailVerified();
        customer.setId(UUID.randomUUID());
        return customerRepository.save(customer);
    }

    private String bearer(Customer customer) {
        return com.ramaking.demo.TestSessions.bearer(jdbcTemplate, jwtTokenProvider, customer.getId());
    }

    private byte[] jwtSecret() {
        return "dummy_jwt_secret_for_testing_purposes_only_must_be_long_enough"
                .getBytes(StandardCharsets.UTF_8);
    }
}
