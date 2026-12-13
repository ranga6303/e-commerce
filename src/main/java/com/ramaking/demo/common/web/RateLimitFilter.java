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

public class RateLimitFilter extends OncePerRequestFilter {

    private final ProxyManager<byte[]> proxyManager;
    private final ProblemDetailWriter problemDetailWriter;
    private final BucketConfiguration productConfiguration;
    private final BucketConfiguration checkoutConfiguration;
    private final BucketConfiguration authConfiguration;

    public RateLimitFilter(ProxyManager<byte[]> proxyManager,
                           RateLimitProperties rateLimitProperties,
                           ProblemDetailWriter problemDetailWriter) {
        this.proxyManager = proxyManager;
        this.problemDetailWriter = problemDetailWriter;
        this.productConfiguration = RateLimitConfiguration.tokensPerMinute(
                rateLimitProperties.productRequestsPerMinute(), rateLimitProperties.refillPeriod());
        this.checkoutConfiguration = RateLimitConfiguration.tokensPerMinute(
                rateLimitProperties.checkoutRequestsPerMinute(), rateLimitProperties.refillPeriod());
        this.authConfiguration = RateLimitConfiguration.tokensPerMinute(
                rateLimitProperties.authRequestsPerMinute(), rateLimitProperties.refillPeriod());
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
        ConsumptionProbe probe = RateLimitConfiguration.bucket(proxyManager, key.getBytes(StandardCharsets.UTF_8), configuration)
                .tryConsumeAndReturnRemaining(1);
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
