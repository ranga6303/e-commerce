package com.ramaking.demo.common.web;

import com.ramaking.demo.TestcontainersConfig;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.connection.RedisConnection;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.nio.charset.StandardCharsets;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {
        "app.rate-limit.product-requests-per-minute=3",
        "app.rate-limit.checkout-requests-per-minute=3",
        "app.rate-limit.refill-period=1s"
})
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(TestcontainersConfig.class)
class RateLimitIT {

    @Autowired MockMvc mockMvc;
    @Autowired RedisConnectionFactory redisConnectionFactory;

    @DynamicPropertySource
    static void containerProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> TestcontainersConfig.MYSQL.getJdbcUrl());
        registry.add("spring.datasource.username", () -> TestcontainersConfig.MYSQL.getUsername());
        registry.add("spring.datasource.password", () -> TestcontainersConfig.MYSQL.getPassword());
        registry.add("spring.data.redis.host", () -> TestcontainersConfig.REDIS.getHost());
        registry.add("spring.data.redis.port", () -> TestcontainersConfig.REDIS.getFirstMappedPort());
    }

    @Test
    void allowsRequestsWithinLimitAndUsesRedisState() throws Exception {
        String ip = uniqueIp();
        for (int i = 0; i < 3; i++) {
            mockMvc.perform(get("/api/v1/products").with(remoteAddress(ip)))
                    .andExpect(status().isOk());
        }

        try (RedisConnection connection = redisConnectionFactory.getConnection()) {
            Set<byte[]> keys = connection.keys("*".getBytes(StandardCharsets.UTF_8));
            assertThat(keys).isNotEmpty();
        }
    }

    @Test
    void rejectsExcessRequestsWithProblemDetailAndTraceId() throws Exception {
        String ip = uniqueIp();
        for (int i = 0; i < 3; i++) {
            mockMvc.perform(get("/api/v1/products").with(remoteAddress(ip)))
                    .andExpect(status().isOk());
        }

        mockMvc.perform(get("/api/v1/products").with(remoteAddress(ip)).header("X-Trace-Id", "rate-limit-trace"))
                .andExpect(status().isTooManyRequests())
                .andExpect(content().contentTypeCompatibleWith("application/problem+json"))
                .andExpect(header().string("Retry-After", "1"))
                .andExpect(jsonPath("$.type").value("about:blank"))
                .andExpect(jsonPath("$.title").value("Too Many Requests"))
                .andExpect(jsonPath("$.status").value(429))
                .andExpect(jsonPath("$.detail").value("Rate limit exceeded"))
                .andExpect(jsonPath("$.instance").value("/api/v1/products"))
                .andExpect(jsonPath("$.code").value("RATE_LIMIT_EXCEEDED"))
                .andExpect(jsonPath("$.traceId").isString())
                .andExpect(jsonPath("$.error").doesNotExist());
    }

    @Test
    void recoversAfterConfiguredRefillPeriod() throws Exception {
        String ip = uniqueIp();
        for (int i = 0; i < 4; i++) {
            var result = mockMvc.perform(get("/api/v1/products").with(remoteAddress(ip))).andReturn();
            if (i < 3) {
                assertThat(result.getResponse().getStatus()).isEqualTo(200);
            } else {
                assertThat(result.getResponse().getStatus()).isEqualTo(429);
            }
        }

        await().atMost(java.time.Duration.ofSeconds(2)).untilAsserted(() ->
                mockMvc.perform(get("/api/v1/products").with(remoteAddress(ip)))
                        .andExpect(status().isOk()));
    }

    @Test
    void keepsDistinctIdentitiesInIndependentBuckets() throws Exception {
        String firstIp = uniqueIp();
        String secondIp = uniqueIp();
        for (int i = 0; i < 3; i++) {
            mockMvc.perform(get("/api/v1/products").with(remoteAddress(firstIp)))
                    .andExpect(status().isOk());
        }
        mockMvc.perform(get("/api/v1/products").with(remoteAddress(firstIp)))
                .andExpect(status().isTooManyRequests());
        mockMvc.perform(get("/api/v1/products").with(remoteAddress(secondIp)))
                .andExpect(status().isOk());
    }

    @Test
    void serializesConcurrentRequestsAgainstOneRedisBucketAtomically() throws Exception {
        String ip = uniqueIp();
        ExecutorService executor = Executors.newFixedThreadPool(10);
        try {
            var futures = java.util.stream.IntStream.range(0, 10)
                    .mapToObj(ignored -> executor.submit(() -> mockMvc.perform(
                            get("/api/v1/products").with(remoteAddress(ip))).andReturn().getResponse().getStatus()))
                    .toList();
            long successful = 0;
            long limited = 0;
            for (Future<Integer> future : futures) {
                if (future.get() == 200) {
                    successful++;
                } else if (future.get() == 429) {
                    limited++;
                }
            }
            assertThat(successful).isEqualTo(3);
            assertThat(limited).isEqualTo(7);
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    void returnsSafeProblemDetailsForMalformedAndInvalidRequests() throws Exception {
        mockMvc.perform(post("/api/v1/auth/register")
                        .contentType("application/json")
                        .content("{not-json"))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith("application/problem+json"))
                .andExpect(jsonPath("$.code").value("BAD_REQUEST"))
                .andExpect(jsonPath("$.detail").value("Request is malformed"))
                .andExpect(jsonPath("$.traceId").isString())
                .andExpect(jsonPath("$.exception").doesNotExist());

        mockMvc.perform(post("/api/v1/auth/register")
                        .contentType("application/json")
                        .content("{}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"))
                .andExpect(jsonPath("$.errors").isArray());

        mockMvc.perform(get("/api/v1/products/not-a-uuid"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("BAD_REQUEST"));

        mockMvc.perform(get("/api/v1/products?limit=not-a-number"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("BAD_REQUEST"));
    }

    @Test
    void reportsMissingHeadersAndUnsupportedMethodsWithoutInternalDetails() throws Exception {
        mockMvc.perform(post("/api/v1/webhooks/razorpay")
                        .contentType("application/json")
                        .content("{}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("MISSING_HEADER"))
                .andExpect(jsonPath("$.detail").value("X-Razorpay-Signature header is required"))
                .andExpect(jsonPath("$.trace").doesNotExist());

        mockMvc.perform(post("/api/v1/products"))
                .andExpect(status().isUnauthorized())
                .andExpect(content().contentTypeCompatibleWith("application/problem+json"))
                .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));

        mockMvc.perform(put("/api/v1/auth/register")
                        .contentType("application/json")
                        .content("{}"))
                .andExpect(status().isMethodNotAllowed())
                .andExpect(content().contentTypeCompatibleWith("application/problem+json"))
                .andExpect(jsonPath("$.code").value("METHOD_NOT_ALLOWED"));

        mockMvc.perform(post("/api/v1/auth/register")
                        .contentType("text/plain")
                        .content("not-json"))
                .andExpect(status().isUnsupportedMediaType())
                .andExpect(content().contentTypeCompatibleWith("application/problem+json"))
                .andExpect(jsonPath("$.code").value("UNSUPPORTED_MEDIA_TYPE"));
    }

    private static RequestPostProcessor remoteAddress(String ip) {
        return request -> {
            request.setRemoteAddr(ip);
            return request;
        };
    }

    private static String uniqueIp() {
        byte[] bytes = UUID.randomUUID().toString().getBytes(StandardCharsets.UTF_8);
        return "10." + (bytes[0] & 0xff) + "." + (bytes[1] & 0xff) + "." + (bytes[2] & 0xff);
    }
}
