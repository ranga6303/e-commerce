package com.ramaking.demo.common.web;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.ConstructorBinding;

import java.time.Duration;

@ConfigurationProperties(prefix = "app.rate-limit")
public record RateLimitProperties(
        int productRequestsPerMinute,
        int checkoutRequestsPerMinute,
        int authRequestsPerMinute,
        Duration refillPeriod,
        Duration connectionTimeout,
        Duration commandTimeout,
        Duration executionDeadline,
        Duration circuitOpenDuration) {

    public RateLimitProperties(int productRequestsPerMinute, int checkoutRequestsPerMinute, Duration refillPeriod) {
        this(productRequestsPerMinute, checkoutRequestsPerMinute, 20, refillPeriod,
                Duration.ofMillis(500), Duration.ofMillis(500), Duration.ofSeconds(1), Duration.ofSeconds(10));
    }

    public RateLimitProperties(int productRequestsPerMinute, int checkoutRequestsPerMinute,
                               int authRequestsPerMinute, Duration refillPeriod) {
        this(productRequestsPerMinute, checkoutRequestsPerMinute, authRequestsPerMinute, refillPeriod,
                Duration.ofMillis(500), Duration.ofMillis(500), Duration.ofSeconds(1), Duration.ofSeconds(10));
    }

    @ConstructorBinding
    public RateLimitProperties {
        if (productRequestsPerMinute < 1 || checkoutRequestsPerMinute < 1 || authRequestsPerMinute < 1) {
            throw new IllegalArgumentException("Rate-limit capacities must be positive");
        }
        if (refillPeriod == null || refillPeriod.isZero() || refillPeriod.isNegative()) {
            throw new IllegalArgumentException("Rate-limit refill period must be positive");
        }
        if (connectionTimeout == null || commandTimeout == null || executionDeadline == null || circuitOpenDuration == null
                || connectionTimeout.isNegative() || commandTimeout.isNegative() || executionDeadline.isNegative()
                || circuitOpenDuration.isNegative() || executionDeadline.isZero() || circuitOpenDuration.isZero()) {
            throw new IllegalArgumentException("Rate-limit timeout and circuit settings must be positive");
        }
    }
}
