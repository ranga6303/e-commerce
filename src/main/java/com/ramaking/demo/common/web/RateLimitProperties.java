package com.ramaking.demo.common.web;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

@ConfigurationProperties(prefix = "app.rate-limit")
public record RateLimitProperties(
        int productRequestsPerMinute,
        int checkoutRequestsPerMinute,
        Duration refillPeriod) {

    public RateLimitProperties {
        if (productRequestsPerMinute < 1 || checkoutRequestsPerMinute < 1) {
            throw new IllegalArgumentException("Rate-limit capacities must be positive");
        }
        if (refillPeriod == null || refillPeriod.isZero() || refillPeriod.isNegative()) {
            throw new IllegalArgumentException("Rate-limit refill period must be positive");
        }
    }
}
