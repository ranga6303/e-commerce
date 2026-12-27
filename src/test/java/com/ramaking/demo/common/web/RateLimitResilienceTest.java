package com.ramaking.demo.common.web;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ramaking.demo.common.exception.ProblemDetailWriter;
import io.github.bucket4j.distributed.proxy.ProxyManager;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class RateLimitResilienceTest {
    @SuppressWarnings("unchecked")
    private final ProxyManager<byte[]> redis = mock(ProxyManager.class);
    private final RateLimitFilter filter = new RateLimitFilter(redis,
            new RateLimitProperties(5, 5, 5, Duration.ofMinutes(1), Duration.ofMillis(500),
                    Duration.ofMillis(500), Duration.ofMillis(250), Duration.ofSeconds(10)),
            new ProblemDetailWriter(new ObjectMapper()), () -> {});
    private final ThreadPoolExecutor pool =
            (ThreadPoolExecutor) ReflectionTestUtils.getField(filter, "limiterExecutor");

    @AfterEach
    void close() throws Exception {
        filter.shutdownLimiterExecutor();
        assertThat(pool.awaitTermination(2, TimeUnit.SECONDS)).isTrue();
    }

    @Test
    void healthAndWebhooksBypassCustomerLimiter() throws Exception {
        for (String path : java.util.List.of("/actuator/health", "/api/v1/webhooks/razorpay")) {
            var request = new MockHttpServletRequest(path.startsWith("/actuator") ? "GET" : "POST", path);
            var response = new MockHttpServletResponse();
            filter.doFilter(request, response, (req, res) -> response.setStatus(204));
            assertThat(response.getStatus()).isEqualTo(204);
        }
        verifyNoInteractions(redis);
        assertThat(pool.getTaskCount()).isZero();
    }

    @Test
    void rejectedSubmissionDoesNotOpenRedisCircuit() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(pool.getMaximumPoolSize() + pool.getQueue().remainingCapacity());
        Runnable busy = () -> {
            try {
                release.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            } finally {
                done.countDown();
            }
        };
        int capacity = (int) done.getCount();
        for (int i = 0; i < capacity; i++) pool.execute(busy);
        try {
            assertThat(request("auth/login")).isEqualTo(503);
            assertThat(request("products")).isEqualTo(200);
            verifyNoInteractions(redis);
        } finally {
            release.countDown();
        }
        assertThat(done.await(2, TimeUnit.SECONDS)).isTrue();
        when(redis.builder()).thenThrow(new IllegalStateException("dependency down"));
        assertThat(request("auth/login")).isEqualTo(503);
        verify(redis).builder();
    }

    @Test
    void queuedDeadlineRemovesWorkWithoutOpeningRedisCircuit() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        for (int i = 0; i < pool.getMaximumPoolSize(); i++) {
            pool.execute(() -> {
                try {
                    release.await(5, TimeUnit.SECONDS);
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                }
            });
        }
        try {
            assertThat(request("auth/login")).isEqualTo(503);
            assertThat(pool.getQueue()).isEmpty();
            verifyNoInteractions(redis);
        } finally {
            release.countDown();
        }
        assertThat(request("cart/items")).isEqualTo(200);
    }

    @Test
    void deadlineOpensCircuitAndCancelsBlockedWork() throws Exception {
        CountDownLatch interrupted = new CountDownLatch(1);
        when(redis.builder()).thenAnswer(call -> {
            try {
                new CountDownLatch(1).await(5, TimeUnit.SECONDS);
            } catch (InterruptedException ex) {
                interrupted.countDown();
                Thread.currentThread().interrupt();
            }
            throw new IllegalStateException("dependency down");
        });
        long start = System.nanoTime();
        assertThat(request("auth/login")).isEqualTo(503);
        assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(2));
        assertThat(request("auth/register")).isEqualTo(503);
        assertThat(request("products")).isEqualTo(200);
        verify(redis).builder();
        assertThat(interrupted.await(2, TimeUnit.SECONDS)).isTrue();
    }

    @Test
    void shutdownStopsWorkersAndRejectsFurtherSubmissions() throws Exception {
        assertThat(request("cart/items")).isEqualTo(200);
        filter.shutdownLimiterExecutor();
        assertThat(pool.awaitTermination(2, TimeUnit.SECONDS)).isTrue();
        assertThat(request("auth/login")).isEqualTo(503);
        verifyNoInteractions(redis);
    }

    private int request(String path) throws Exception {
        var request = new MockHttpServletRequest(path.equals("products") ? "GET" : "POST", "/api/v1/" + path);
        var response = new MockHttpServletResponse();
        filter.doFilter(request, response, (req, res) -> response.setStatus(200));
        return response.getStatus();
    }
}
