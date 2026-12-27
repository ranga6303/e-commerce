package com.ramaking.demo.customer.internal.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ramaking.demo.TestDatabaseCleaner;
import com.ramaking.demo.TestcontainersConfig;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mail.javamail.JavaMailSenderImpl;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.utility.DockerImageName;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.sql.Timestamp;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(properties = "app.email.provider=smtp")
@ActiveProfiles("test")
class MailpitEmailOutboxIT {

    // Other cached test contexts can claim shared outbox rows with the logging provider.
    private static final MySQLContainer<?> MAIL_DB = new MySQLContainer<>("mysql:8.4");
    private static final GenericContainer<?> MAILPIT = new GenericContainer<>(
            DockerImageName.parse("axllent/mailpit:v1.21.8"))
            .withExposedPorts(1025, 8025)
            .waitingFor(Wait.forHttp("/").forPort(8025));

    @Autowired JdbcTemplate jdbc;
    @Autowired EmailOutboxService outbox;
    @Autowired JavaMailSenderImpl mailSender;
    @Autowired ObjectMapper objectMapper;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", MAIL_DB::getJdbcUrl);
        registry.add("spring.datasource.username", MAIL_DB::getUsername);
        registry.add("spring.datasource.password", MAIL_DB::getPassword);
        registry.add("spring.flyway.user", MAIL_DB::getUsername);
        registry.add("spring.flyway.password", MAIL_DB::getPassword);
        registry.add("spring.data.redis.host", () -> {
            TestcontainersConfig.REDIS.start();
            return TestcontainersConfig.REDIS.getHost();
        });
        registry.add("spring.data.redis.port", () -> TestcontainersConfig.REDIS.getFirstMappedPort());
        registry.add("app.email.host", MAILPIT::getHost);
        registry.add("app.email.port", () -> MAILPIT.getMappedPort(1025));
    }

    static {
        MAIL_DB.start();
        MAILPIT.start();
    }

    @BeforeEach
    void clean() {
        TestDatabaseCleaner.clean(jdbc);
        clearMailpit();
    }

    @Test
    void encryptedOutboxDeliversVerificationAndResetMessagesThroughMailpit() throws Exception {
        outbox.enqueue("verify@example.test", "Verify your email", "http://test/verify?token=one", "verify:key");
        outbox.enqueue("reset@example.test", "Reset your password", "http://test/reset?token=two", "reset:key");

        outbox.deliverOne();
        outbox.deliverOne();

        JsonNode messages = messages();
        assertThat(messages.get("messages").size()).isEqualTo(2);
        assertThat(messages.toString()).contains("verify@example.test", "reset@example.test");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM email_outbox WHERE sent_at IS NOT NULL", Integer.class))
                .isEqualTo(2);
        String stored = jdbc.queryForObject("SELECT body FROM email_outbox ORDER BY created_at LIMIT 1", String.class);
        assertThat(stored).doesNotContain("token=one").contains(".");
    }

    @Test
    @ExtendWith(OutputCaptureExtension.class)
    void smtpFailureLeavesDurableRetryAndRecoversAfterMailpitRecovery(CapturedOutput output) throws Exception {
        var settings = mailSender.getJavaMailProperties();
        assertThat(settings.getProperty("mail.smtp.auth")).isEqualTo("false");
        assertThat(settings.getProperty("mail.smtp.starttls.required")).isEqualTo("false");
        outbox.enqueue("retry@example.test", "Retry", "http://test/reset?token=retry", "retry:key");
        int availablePort = mailSender.getPort();
        mailSender.setPort(1);
        try {
            outbox.deliverOne();
            assertThat(jdbc.queryForObject("SELECT last_error FROM email_outbox", String.class))
                    .isEqualTo("CONNECTION_FAILURE");
            assertThat(output.getAll().contains("CONNECTION_FAILURE")).isTrue();
            assertThat(output.getAll().contains("nextRetry")).isTrue();
            assertThat(output.getAll().contains("retry@example.test") || output.getAll().contains("token=retry")
                    || output.getAll().contains("Connection refused")).isFalse();
            assertThat(jdbc.queryForObject("SELECT sent_at FROM email_outbox WHERE recipient = ?", Object.class,
                    "retry@example.test")).isNull();
            assertThat(jdbc.queryForObject("SELECT attempts FROM email_outbox WHERE recipient = ?", Integer.class,
                    "retry@example.test")).isEqualTo(1);
        } finally {
            mailSender.setPort(availablePort);
        }
        jdbc.update("UPDATE email_outbox SET available_at = NOW(6) WHERE recipient = ?", "retry@example.test");
        outbox.deliverOne();
        assertThat(jdbc.queryForObject("SELECT sent_at FROM email_outbox WHERE recipient = ?", Object.class,
                "retry@example.test")).isNotNull();
        assertThat(messages().toString()).contains("retry@example.test");
        assertThat(output.getAll().contains("SMTP submission accepted")).isTrue();
        assertThat(output.getAll().contains("\"recovered\":true")).isTrue();
        assertThat(jdbc.queryForObject("SELECT attempts FROM email_outbox WHERE last_error IS NULL", Integer.class))
                .isEqualTo(2);
    }

    @Test
    void failedDeliveryUsesBoundedBackoffAndKeepsCommittedOutboxRow() {
        outbox.enqueue("backoff@example.test", "Retry", "http://test/reset?token=backoff", "backoff:key");
        int availablePort = mailSender.getPort();
        Instant before = Instant.now();
        mailSender.setPort(1);
        try {
            outbox.deliverOne();
        } finally {
            mailSender.setPort(availablePort);
        }

        Timestamp nextAttempt = jdbc.queryForObject(
                "SELECT available_at FROM email_outbox WHERE recipient = ?", Timestamp.class, "backoff@example.test");
        assertThat(jdbc.queryForObject("SELECT attempts FROM email_outbox WHERE recipient = ?", Integer.class,
                "backoff@example.test")).isEqualTo(1);
        long backoffSeconds = Duration.between(before, nextAttempt.toInstant()).getSeconds();
        assertThat(backoffSeconds).isBetween(90L, 150L);
        assertThat(jdbc.queryForObject("SELECT sent_at FROM email_outbox WHERE recipient = ?", Object.class,
                "backoff@example.test")).isNull();
    }

    @Test
    void concurrentWorkersClaimDistinctRowsAndNormalCompletionPreventsDuplicates() throws Exception {
        outbox.enqueue("worker-one@example.test", "Worker one", "http://test/one", "worker-one:key");
        outbox.enqueue("worker-two@example.test", "Worker two", "http://test/two", "worker-two:key");

        ExecutorService workers = Executors.newFixedThreadPool(2);
        try {
            var first = workers.submit(outbox::deliverOne);
            var second = workers.submit(outbox::deliverOne);
            first.get(10, TimeUnit.SECONDS);
            second.get(10, TimeUnit.SECONDS);
        } finally {
            workers.shutdownNow();
        }

        outbox.deliverOne();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM email_outbox WHERE sent_at IS NOT NULL", Integer.class))
                .isEqualTo(2);
        assertThat(messages().get("messages").size()).isEqualTo(2);
    }

    private JsonNode messages() throws Exception {
        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create("http://" + MAILPIT.getHost() + ":" + MAILPIT.getMappedPort(8025) + "/api/v1/messages"))
                .timeout(Duration.ofSeconds(5)).GET().build();
        HttpResponse<String> response = HttpClient.newHttpClient().send(request,
                HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).isEqualTo(200);
        return objectMapper.readTree(response.body());
    }

    private void clearMailpit() {
        try {
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create("http://" + MAILPIT.getHost() + ":" + MAILPIT.getMappedPort(8025) + "/api/v1/messages"))
                    .timeout(Duration.ofSeconds(5)).DELETE().build();
            HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.discarding());
        } catch (Exception ignored) {
            // The failure/recovery test intentionally stops Mailpit after setup.
        }
    }
}
