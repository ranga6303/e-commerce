package com.ramaking.demo.customer;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ramaking.demo.TestDatabaseCleaner;
import com.ramaking.demo.TestcontainersConfig;
import com.ramaking.demo.common.security.JwtProperties;
import com.ramaking.demo.common.security.JwtTokenProvider;
import com.ramaking.demo.customer.internal.entity.Customer;
import com.ramaking.demo.customer.internal.repository.CustomerRepository;
import com.ramaking.demo.customer.internal.service.EmailBodyProtector;
import com.ramaking.demo.integration.razorpay.PaymentGateway;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.testcontainers.containers.GenericContainer;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import static org.awaitility.Awaitility.await;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = "app.rate-limit.circuit-open-duration=1s")
@AutoConfigureMockMvc
@ActiveProfiles("test")
class CustomerAuthenticationLifecycleIT {

    // Restart the server inside a dedicated container so its published port stays stable.
    private static final GenericContainer<?> REDIS = new GenericContainer<>("redis:7.4-alpine")
            .withExposedPorts(6379)
            .withCommand("sh", "-c", "redis-server --save '' --appendonly no; "
                    + "until test -f /tmp/restart; do sleep 0.1; done; exec redis-server");

    private static final String EMAIL_KEY = "test-email-encryption-key-that-is-at-least-32-bytes-long";

    @Autowired MockMvc mockMvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired CustomerRepository customers;
    @Autowired PasswordEncoder encoder;
    @Autowired JwtTokenProvider jwt;
    @Autowired JwtProperties jwtProperties;
    @Autowired ObjectMapper objectMapper;
    @MockBean PaymentGateway paymentGateway;

    @DynamicPropertySource
    static void containers(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> {
            TestcontainersConfig.MYSQL.start();
            return TestcontainersConfig.MYSQL.getJdbcUrl();
        });
        registry.add("spring.datasource.username", () -> TestcontainersConfig.MYSQL.getUsername());
        registry.add("spring.datasource.password", () -> TestcontainersConfig.MYSQL.getPassword());
        registry.add("spring.flyway.user", TestcontainersConfig.MYSQL::getUsername);
        registry.add("spring.flyway.password", TestcontainersConfig.MYSQL::getPassword);
        REDIS.start();
        registry.add("spring.data.redis.host", REDIS::getHost);
        registry.add("spring.data.redis.port", REDIS::getFirstMappedPort);
    }

    @BeforeEach
    void clean() {
        TestDatabaseCleaner.clean(jdbc);
    }

    @Test
    void concurrentDuplicateRegistrationCreatesOneCustomerAndReturnsGenericResponses() throws Exception {
        String email = uniqueEmail();
        Callable<Integer> register = () -> mockMvc.perform(post("/api/v1/auth/register")
                        .contentType(APPLICATION_JSON)
                        .content(registration(email, "password123")))
                .andReturn().getResponse().getStatus();

        List<Integer> statuses = concurrently(register, register);

        assertThat(statuses).containsExactlyInAnyOrder(201, 201);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM customers WHERE email = ?", Integer.class, email))
                .isEqualTo(1);
    }

    @Test
    void verificationTokenExpiresAndCannotBeReplayed() throws Exception {
        String email = uniqueEmail();
        register(email, "password123");
        String token = tokenFromLatestEmail(email, "token=");
        jdbc.update("UPDATE email_verification_tokens SET expires_at = DATE_SUB(NOW(6), INTERVAL 1 SECOND) "
                        + "WHERE token_hash = ?", hash(token));

        mockMvc.perform(post("/api/v1/auth/verify-email").contentType(APPLICATION_JSON)
                        .content(tokenRequest(token)))
                .andExpect(status().isUnauthorized());
        assertThat(jdbc.queryForObject("SELECT email_verified FROM customers WHERE email = ?", Boolean.class, email))
                .isFalse();
    }

    @Test
    void concurrentVerificationConsumptionAllowsOnlyOneRequest() throws Exception {
        String email = uniqueEmail();
        register(email, "password123");
        String token = tokenFromLatestEmail(email, "token=");
        Callable<Integer> verify = () -> mockMvc.perform(post("/api/v1/auth/verify-email")
                        .contentType(APPLICATION_JSON).content(tokenRequest(token)))
                .andReturn().getResponse().getStatus();

        List<Integer> statuses = concurrently(verify, verify);

        assertThat(statuses).contains(200, 401);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM email_verification_tokens "
                + "WHERE token_hash = ? AND consumed_at IS NOT NULL", Integer.class, hash(token)))
                .isEqualTo(1);
    }

    @Test
    void jwtRejectsWrongIssuerAudienceMissingAndMalformedSessionIdentifiers() throws Exception {
        UUID id = verifiedCustomer("claims@example.test", "password-a").getId();
        assertUnauthorized(jwtWithClaims(id, "wrong-issuer", jwtProperties.getAudience(), null));
        assertUnauthorized(jwtWithClaims(id, jwtProperties.getIssuer(), "wrong-audience", null));
        assertUnauthorized(jwtWithClaims(id, jwtProperties.getIssuer(), jwtProperties.getAudience(), null));
        assertUnauthorized(jwtWithClaims(id, jwtProperties.getIssuer(), jwtProperties.getAudience(), "not-a-uuid"));
    }

    @Test
    void refreshRotationExpiresAndReplayRevokesTheSessionFamily() throws Exception {
        Customer customer = verifiedCustomer("rotate@example.test", "old-password");
        Login login = login(customer.getEmail(), "old-password");

        var rotated = mockMvc.perform(post("/api/v1/auth/refresh")
                        .cookie(new Cookie("refresh_token", login.refresh())))
                .andExpect(status().isOk()).andReturn();
        String rotatedAccess = json(rotated.getResponse().getContentAsString()).get("token").asText();

        mockMvc.perform(post("/api/v1/auth/refresh")
                        .cookie(new Cookie("refresh_token", login.refresh())))
                .andExpect(status().isUnauthorized());
        assertUnauthorized(rotatedAccess);

        jdbc.update("UPDATE auth_sessions SET expires_at = DATE_SUB(NOW(6), INTERVAL 1 SECOND) "
                + "WHERE customer_id = UUID_TO_BIN(?)", customer.getId().toString());
        mockMvc.perform(post("/api/v1/auth/refresh")
                        .cookie(new Cookie("refresh_token", login.refresh())))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void concurrentRefreshHasOneWinnerAndOneReplay() throws Exception {
        Customer customer = verifiedCustomer("concurrent-refresh@example.test", "password-a");
        Login login = login(customer.getEmail(), "password-a");
        Callable<Integer> refresh = () -> mockMvc.perform(post("/api/v1/auth/refresh")
                        .cookie(new Cookie("refresh_token", login.refresh())))
                .andReturn().getResponse().getStatus();

        List<Integer> statuses = concurrently(refresh, refresh);

        assertThat(statuses).contains(200, 401);
    }

    @Test
    void independentDeviceSessionsRemainIndependentAndLogoutAllRevokesBoth() throws Exception {
        Customer customer = verifiedCustomer("devices@example.test", "password-a");
        Login first = login(customer.getEmail(), "password-a");
        Login second = login(customer.getEmail(), "password-a");

        mockMvc.perform(post("/api/v1/auth/logout").header("Authorization", "Bearer " + first.access())
                        .cookie(new Cookie("refresh_token", first.refresh())))
                .andExpect(status().isOk());
        assertUnauthorized(first.access());
        mockMvc.perform(get("/api/v1/cart").header("Authorization", "Bearer " + second.access()))
                .andExpect(status().isOk());

        mockMvc.perform(post("/api/v1/auth/logout-all").header("Authorization", "Bearer " + second.access()))
                .andExpect(status().isOk());
        assertUnauthorized(second.access());
    }

    @Test
    void forgotPasswordDoesNotEnumerateAndResetRejectsOldPassword() throws Exception {
        Customer customer = verifiedCustomer("reset@example.test", "old-password");
        Login beforeReset = login(customer.getEmail(), "old-password");
        String existing = forgot(customer.getEmail());
        String missing = forgot("missing-" + UUID.randomUUID() + "@example.test");
        assertThat(existing).isNotBlank();
        assertThat(missing).isNull();

        mockMvc.perform(post("/api/v1/auth/reset-password").contentType(APPLICATION_JSON)
                        .content(resetRequest(existing, "new-password")))
                .andExpect(status().isOk());
        mockMvc.perform(post("/api/v1/auth/reset-password").contentType(APPLICATION_JSON)
                        .content(resetRequest(existing, "another-password")))
                .andExpect(status().isUnauthorized());
        loginExpectUnauthorized(customer.getEmail(), "old-password");
        login(customer.getEmail(), "new-password");
        assertUnauthorized(beforeReset.access());
    }

    @Test
    void expiredAndConcurrentPasswordResetTokensAreSingleUse() throws Exception {
        Customer customer = verifiedCustomer("reset-expiry@example.test", "old-password");
        String expired = forgot(customer.getEmail());
        jdbc.update("UPDATE password_reset_tokens SET expires_at = DATE_SUB(NOW(6), INTERVAL 1 SECOND) "
                        + "WHERE token_hash = ?", hash(expired));
        mockMvc.perform(post("/api/v1/auth/reset-password").contentType(APPLICATION_JSON)
                        .content(resetRequest(expired, "new-password")))
                .andExpect(status().isUnauthorized());

        String token = forgot(customer.getEmail());
        Callable<Integer> reset = () -> mockMvc.perform(post("/api/v1/auth/reset-password")
                        .contentType(APPLICATION_JSON).content(resetRequest(token, "new-password")))
                .andReturn().getResponse().getStatus();
        List<Integer> statuses = concurrently(reset, reset);
        assertThat(statuses).contains(200, 401);
    }

    @Test
    void refreshCookieRejectsUntrustedOriginAndHasSecureAttributesInProductionShape() throws Exception {
        Customer customer = verifiedCustomer("origin@example.test", "password-a");
        Login login = login(customer.getEmail(), "password-a");
        mockMvc.perform(post("/api/v1/auth/refresh")
                        .header("Origin", "https://evil.example")
                        .cookie(new Cookie("refresh_token", login.refresh())))
                .andExpect(status().isUnauthorized());
        assertThat(login.cookie()).contains("HttpOnly");
        assertThat(login.cookie()).contains("SameSite=Strict");
        assertThat(login.cookie()).contains("Path=/api/v1/auth");
    }

    @Test
    void emailOutboxStoresEncryptedBodyNotRawToken() throws Exception {
        String email = uniqueEmail();
        register(email, "password123");
        String stored = jdbc.queryForObject("SELECT body FROM email_outbox WHERE recipient = ?", String.class, email);
        assertThat(stored).doesNotContain("token=");
        assertThat(stored).contains(".");
        assertThat(new EmailBodyProtector(EMAIL_KEY).decrypt(stored)).contains("token=");
    }

    @Test
    void redisOutageAndRestartKeepMysqlRevocationAuthoritative() throws Exception {
        Customer customer = verifiedCustomer("redis-outage@example.test", "password-a");
        Login revoked = login(customer.getEmail(), "password-a");
        Login surviving = login(customer.getEmail(), "password-a");
        mockMvc.perform(post("/api/v1/auth/logout")
                        .header("Authorization", "Bearer " + revoked.access())
                        .cookie(new Cookie("refresh_token", revoked.refresh())))
                .andExpect(status().isOk());

        Login logout = login(customer.getEmail(), "password-a");
        Customer second = verifiedCustomer("logout-all@example.test", "password-a");
        Login deviceA = login(second.getEmail(), "password-a");
        Login deviceB = login(second.getEmail(), "password-a");
        UUID product = UUID.randomUUID();
        jdbc.update("INSERT INTO products (id,title,price_in_paise,stock_quantity) VALUES (UUID_TO_BIN(?),'Item',100,1)",
                product.toString());
        String bearer = "Bearer " + surviving.access();
        assertThat(REDIS.execInContainer("redis-cli", "shutdown", "nosave").getExitCode()).isZero();
        try {
            await().atMost(java.time.Duration.ofSeconds(5)).until(() ->
                    REDIS.execInContainer("redis-cli", "ping").getExitCode() != 0);
            long outageStarted = System.nanoTime();
            assertUnauthorized(revoked.access());
            System.out.println("Redis outage revoked-access HTTP response ms="
                    + ((System.nanoTime() - outageStarted) / 1_000_000));
            for (String action : List.of("login", "register", "refresh", "forgot-password", "reset-password",
                    "verify-email", "verification/resend")) {
                mockMvc.perform(post("/api/v1/auth/" + action)).andExpect(status().isServiceUnavailable())
                        .andExpect(jsonPath("$.code").value("RATE_LIMIT_UNAVAILABLE"));
            }
            mockMvc.perform(get("/api/v1/products")).andExpect(status().isOk());
            mockMvc.perform(get("/api/v1/orders").header("Authorization", bearer)).andExpect(status().isOk());
            mockMvc.perform(post("/api/v1/checkout").header("Authorization", bearer))
                    .andExpect(status().isServiceUnavailable());
            mockMvc.perform(post("/api/v1/webhooks/razorpay").contentType(APPLICATION_JSON).content("{}"))
                    .andExpect(status().isBadRequest());
            mockMvc.perform(post("/api/v1/auth/logout").header("Authorization", "Bearer " + logout.access())
                    .cookie(new Cookie("refresh_token", logout.refresh()))).andExpect(status().isOk());
            assertUnauthorized(logout.access());
            mockMvc.perform(post("/api/v1/auth/logout-all").header("Authorization", "Bearer " + deviceA.access()))
                    .andExpect(status().isOk());
            assertUnauthorized(deviceB.access());
            org.junit.jupiter.api.Assertions.assertAll(
                    () -> mockMvc.perform(get("/api/v1/products/" + product)).andExpect(status().isOk()),
                    () -> mockMvc.perform(post("/api/v1/cart/items").header("Authorization", bearer))
                            .andExpect(status().isServiceUnavailable()),
                    () -> mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                            .put("/api/v1/cart/items/" + product).header("Authorization", bearer))
                            .andExpect(status().isServiceUnavailable()),
                    () -> mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                            .delete("/api/v1/cart/items/" + product).header("Authorization", bearer))
                            .andExpect(status().isServiceUnavailable()));
        } finally {
            REDIS.execInContainer("touch", "/tmp/restart");
            await().atMost(java.time.Duration.ofSeconds(15)).until(() ->
                    REDIS.execInContainer("redis-cli", "ping").getStdout().trim().equals("PONG")
                    && mockMvc.perform(post("/api/v1/auth/forgot-password").contentType(APPLICATION_JSON)
                    .content("{\"email\":\"absent@example.test\"}")).andReturn().getResponse().getStatus() == 200);
        }
        assertUnauthorized(logout.access());
        assertUnauthorized(deviceA.access());
        assertUnauthorized(deviceB.access());
        assertUnauthorized(revoked.access());
        mockMvc.perform(get("/api/v1/cart").header("Authorization", "Bearer " + surviving.access()))
                .andExpect(status().isOk());
    }

    private Customer verifiedCustomer(String email, String password) {
        Customer customer = new Customer(email.substring(0, email.indexOf('@')), email,
                encoder.encode(password), "Address");
        customer.markEmailVerified();
        customer.setId(UUID.randomUUID());
        return customers.save(customer);
    }

    private void register(String email, String password) throws Exception {
        mockMvc.perform(post("/api/v1/auth/register").contentType(APPLICATION_JSON)
                        .content(registration(email, password))).andExpect(status().isCreated());
    }

    private Login login(String email, String password) throws Exception {
        var result = mockMvc.perform(post("/api/v1/auth/login").contentType(APPLICATION_JSON)
                        .content(loginRequest(email, password))).andExpect(status().isOk()).andReturn();
        JsonNode body = json(result.getResponse().getContentAsString());
        return new Login(body.get("token").asText(), result.getResponse().getCookie("refresh_token").getValue(),
                result.getResponse().getHeader("Set-Cookie"));
    }

    private String forgot(String email) throws Exception {
        mockMvc.perform(post("/api/v1/auth/forgot-password").contentType(APPLICATION_JSON)
                        .content(emailRequest(email))).andExpect(status().isOk());
        List<String> bodies = jdbc.query("SELECT body FROM email_outbox WHERE recipient = ? ORDER BY created_at DESC",
                (rs, row) -> rs.getString(1), email);
        if (bodies.isEmpty()) return null;
        return new EmailBodyProtector(EMAIL_KEY).decrypt(bodies.getFirst())
                .substring(new EmailBodyProtector(EMAIL_KEY).decrypt(bodies.getFirst()).indexOf("token=") + 6);
    }

    private String tokenFromLatestEmail(String email, String marker) {
        String body = jdbc.queryForObject("SELECT body FROM email_outbox WHERE recipient = ? ORDER BY created_at DESC LIMIT 1",
                String.class, email);
        String message = new EmailBodyProtector(EMAIL_KEY).decrypt(body);
        return message.substring(message.indexOf(marker) + marker.length());
    }

    private String jwtWithClaims(UUID id, String issuer, String audience, String sid) {
        var builder = Jwts.builder().subject(id.toString()).issuer(issuer).audience().add(audience).and()
                .id(UUID.randomUUID().toString()).issuedAt(new Date()).expiration(Date.from(Instant.now().plusSeconds(300)));
        if (sid != null) builder.claim("sid", sid);
        return builder.signWith(Keys.hmacShaKeyFor(jwtSecret())).compact();
    }

    private void assertUnauthorized(String access) throws Exception {
        mockMvc.perform(get("/api/v1/cart").header("Authorization", "Bearer " + access))
                .andExpect(status().isUnauthorized());
    }

    private void loginExpectUnauthorized(String email, String password) throws Exception {
        mockMvc.perform(post("/api/v1/auth/login").contentType(APPLICATION_JSON)
                        .content(loginRequest(email, password))).andExpect(status().isUnauthorized());
    }

    private JsonNode json(String value) throws Exception { return objectMapper.readTree(value); }
    private String uniqueEmail() { return UUID.randomUUID() + "@example.test"; }
    private byte[] jwtSecret() { return "dummy_jwt_secret_for_testing_purposes_only_must_be_long_enough".getBytes(StandardCharsets.UTF_8); }
    private String registration(String email, String password) { return "{\"name\":\"Test Customer\",\"email\":\"" + email + "\",\"password\":\"" + password + "\"}"; }
    private String loginRequest(String email, String password) { return "{\"email\":\"" + email + "\",\"password\":\"" + password + "\"}"; }
    private String emailRequest(String email) { return "{\"email\":\"" + email + "\"}"; }
    private String tokenRequest(String token) { return "{\"token\":\"" + token + "\"}"; }
    private String resetRequest(String token, String password) { return "{\"token\":\"" + token + "\",\"password\":\"" + password + "\"}"; }
    private String hash(String value) {
        try {
            return java.util.HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException ex) {
            throw new AssertionError(ex);
        }
    }

    @SafeVarargs
    private final <T> List<T> concurrently(Callable<T>... calls) throws Exception {
        try (ExecutorService executor = Executors.newFixedThreadPool(calls.length)) {
            var ready = new java.util.concurrent.CountDownLatch(calls.length);
            var start = new java.util.concurrent.CountDownLatch(1);
            var futures = java.util.Arrays.stream(calls).map(call -> executor.submit(() -> {
                ready.countDown();
                start.await();
                return call.call();
            })).toList();
            ready.await();
            start.countDown();
            return futures.stream().map(future -> {
                try { return future.get(); }
                catch (Exception ex) { throw new RuntimeException(ex); }
            }).toList();
        }
    }

    private record Login(String access, String refresh, String cookie) {}
}
