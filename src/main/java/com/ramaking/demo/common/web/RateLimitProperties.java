package com.ramaking.demo.common.web;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.ConstructorBinding;

import java.time.Duration;

@ConfigurationProperties(prefix = "app.rate-limit")
public record RateLimitProperties(
        int productRequestsPerMinute,
        int checkoutRequestsPerMinute,
        int authRequestsPerMinute,
        Duration refillPeriod) {

    public RateLimitProperties(int productRequestsPerMinute, int checkoutRequestsPerMinute, Duration refillPeriod) {
        this(productRequestsPerMinute, checkoutRequestsPerMinute, 20, refillPeriod);
    }

    @ConstructorBinding
    public RateLimitProperties {
        if (productRequestsPerMinute < 1 || checkoutRequestsPerMinute < 1 || authRequestsPerMinute < 1) {
            throw new IllegalArgumentException("Rate-limit capacities must be positive");
        }
        if (refillPeriod == null || refillPeriod.isZero() || refillPeriod.isNegative()) {
            throw new IllegalArgumentException("Rate-limit refill period must be positive");
        }
    }
}
