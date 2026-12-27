package com.ramaking.demo.common.web;

import com.ramaking.demo.common.exception.ProblemDetailFactory;
import com.ramaking.demo.common.exception.ProblemDetailWriter;
import io.github.bucket4j.BucketConfiguration;
import io.github.bucket4j.ConsumptionProbe;
import io.github.bucket4j.distributed.proxy.ProxyManager;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.annotation.PreDestroy;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.lang.NonNull;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.Callable;
import java.util.concurrent.FutureTask;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicLong;

public class RateLimitFilter extends OncePerRequestFilter {

    private final ProxyManager<byte[]> proxyManager;
    private final ProblemDetailWriter problemDetailWriter;
    private final BucketConfiguration productConfiguration;
    private final BucketConfiguration checkoutConfiguration;
    private final BucketConfiguration authConfiguration;
    private final Duration executionDeadline;
    private final Duration circuitOpenDuration;
    private final AtomicLong circuitOpenUntil = new AtomicLong();
    private final Runnable redisPing;
    private final ThreadPoolExecutor limiterExecutor = new ThreadPoolExecutor(8, 8, 0L, TimeUnit.MILLISECONDS,
            new ArrayBlockingQueue<>(32), task -> {
        Thread thread = new Thread(task, "rate-limit-worker");
        thread.setDaemon(true);
        return thread;
    }, new ThreadPoolExecutor.AbortPolicy());

    public RateLimitFilter(ProxyManager<byte[]> proxyManager,
                           RateLimitProperties rateLimitProperties,
                           ProblemDetailWriter problemDetailWriter, Runnable redisPing) {
        this.redisPing = redisPing;
        this.proxyManager = proxyManager;
        this.problemDetailWriter = problemDetailWriter;
        this.productConfiguration = RateLimitConfiguration.tokensPerMinute(
                rateLimitProperties.productRequestsPerMinute(), rateLimitProperties.refillPeriod());
        this.checkoutConfiguration = RateLimitConfiguration.tokensPerMinute(
                rateLimitProperties.checkoutRequestsPerMinute(), rateLimitProperties.refillPeriod());
        this.authConfiguration = RateLimitConfiguration.tokensPerMinute(
                rateLimitProperties.authRequestsPerMinute(), rateLimitProperties.refillPeriod());
        this.executionDeadline = rateLimitProperties.executionDeadline();
        this.circuitOpenDuration = rateLimitProperties.circuitOpenDuration();
    }

    @Override
    protected void doFilterInternal(@NonNull HttpServletRequest request,
                                    @NonNull HttpServletResponse response,
                                    @NonNull FilterChain filterChain) throws ServletException, IOException {
        String path = RequestPaths.pathWithinApplication(request);
        if (isAuth(path)) {
            if (!consume(response, request, "rl:auth:" + clientIp(request), authConfiguration)) return;
        } else if (isProductCatalog(path)) {
            if (!consume(response, request, "rl:products:" + clientIp(request), productConfiguration)) {
                return;
            }
        } else if (path.startsWith("/api/v1/cart/items") && switch (request.getMethod()) {
            case "POST", "PUT", "DELETE" -> true;
            default -> false;
        }) {
            // Cart writes require availability but must not consume checkout quota.
            if (!check(response, request, () -> {
                redisPing.run();
                return ConsumptionProbe.consumed(0, 0);
            })) return;
        } else if (isCheckout(request, path)) {
            Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
            if (authentication != null
                    && authentication.isAuthenticated()
                    && !(authentication instanceof AnonymousAuthenticationToken)) {
                if (!consume(response, request, "rl:checkout:" + authentication.getName(), checkoutConfiguration)) {
                    return;
                }
            }
        }
        filterChain.doFilter(request, response);
    }

    private boolean consume(HttpServletResponse response,
                            HttpServletRequest request,
                            String key,
                            BucketConfiguration configuration) throws IOException {
        return check(response, request, () -> RateLimitConfiguration.bucket(proxyManager,
                key.getBytes(StandardCharsets.UTF_8), configuration).tryConsumeAndReturnRemaining(1));
    }

    private boolean check(HttpServletResponse response, HttpServletRequest request,
                          Callable<ConsumptionProbe> operation) throws IOException {
        if (circuitOpenUntil.get() > System.nanoTime()) return unavailable(response, request);
        FutureTask<ConsumptionProbe> task = new FutureTask<>(operation);
        ConsumptionProbe probe;
        try {
            limiterExecutor.execute(task);
            probe = task.get(executionDeadline.toMillis(), TimeUnit.MILLISECONDS);
        } catch (RejectedExecutionException ex) {
            return unavailable(response, request);
        } catch (TimeoutException ex) {
            // A task still in the local queue never contacted Redis.
            boolean queued = limiterExecutor.remove(task);
            task.cancel(true);
            if (!queued) circuitOpenUntil.set(System.nanoTime() + circuitOpenDuration.toNanos());
            return unavailable(response, request);
        } catch (ExecutionException ex) {
            circuitOpenUntil.set(System.nanoTime() + circuitOpenDuration.toNanos());
            return unavailable(response, request);
        } catch (InterruptedException ex) {
            limiterExecutor.remove(task);
            task.cancel(true);
            Thread.currentThread().interrupt();
            return unavailable(response, request);
        }
        if (probe.isConsumed()) {
            return true;
        }
        long retryAfterSeconds = Math.max(1, Duration.ofNanos(probe.getNanosToWaitForRefill()).toSeconds());
        response.setHeader(HttpHeaders.RETRY_AFTER, Long.toString(retryAfterSeconds));
        problemDetailWriter.write(response, ProblemDetailFactory.create(
                HttpStatus.TOO_MANY_REQUESTS,
                "Rate limit exceeded",
                "RATE_LIMIT_EXCEEDED",
                request));
        return false;
    }

    @PreDestroy
    void shutdownLimiterExecutor() {
        limiterExecutor.shutdownNow();
    }

    private boolean unavailable(HttpServletResponse response, HttpServletRequest request) throws IOException {
        if (isFailOpen(request)) return true;
        problemDetailWriter.write(response, ProblemDetailFactory.create(
                HttpStatus.SERVICE_UNAVAILABLE, "Rate limiting service is temporarily unavailable",
                "RATE_LIMIT_UNAVAILABLE", request));
        return false;
    }

    private static boolean isFailOpen(HttpServletRequest request) {
        String path = RequestPaths.pathWithinApplication(request);
        return isProductCatalog(path) || path.equals("/api/v1/auth/logout") || path.equals("/api/v1/auth/logout-all")
                || ("GET".equalsIgnoreCase(request.getMethod())
                && path.startsWith("/api/v1/orders")) || path.startsWith("/actuator/health");
    }

    private static boolean isProductCatalog(String path) {
        return "/api/v1/products".equals(path) || path.startsWith("/api/v1/products/");
    }

    private static boolean isAuth(String path) { return path.startsWith("/api/v1/auth/"); }

    private static boolean isCheckout(HttpServletRequest request, String path) {
        return "POST".equalsIgnoreCase(request.getMethod()) && "/api/v1/checkout".equals(path);
    }

    private static String clientIp(HttpServletRequest request) {
        String remoteAddr = request.getRemoteAddr();
        return remoteAddr == null || remoteAddr.isBlank() ? "unknown" : remoteAddr;
    }
}
