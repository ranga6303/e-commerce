package com.ramaking.demo.integration.razorpay;

import jakarta.validation.constraints.NotBlank;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

import java.time.Duration;

@Validated
@ConfigurationProperties(prefix = "app.razorpay")
public class RazorpayProperties {

    @NotBlank
    private String keyId;

    @NotBlank
    private String keySecret;

    @NotBlank
    private String webhookSecret;
    private String apiUrl = "https://api.razorpay.com";

    private Duration operationTimeout = Duration.ofSeconds(10);
    private int retryMaxAttempts = 3;
    private Duration retryWaitDuration = Duration.ofMillis(200);
    private double retryBackoffMultiplier = 2.0;
    private Duration checkoutGracePeriod = Duration.ofSeconds(1);
    private Duration httpConnectTimeout = Duration.ofSeconds(2);
    private Duration httpReadTimeout = Duration.ofSeconds(9);
    private Duration reconciliationWindow = Duration.ofMinutes(30);

    public String getKeyId() { return keyId; }
    public void setKeyId(String keyId) { this.keyId = keyId; }
    public String getKeySecret() { return keySecret; }
    public void setKeySecret(String keySecret) { this.keySecret = keySecret; }
    public String getWebhookSecret() { return webhookSecret; }
    public void setWebhookSecret(String webhookSecret) { this.webhookSecret = webhookSecret; }
    public String getApiUrl() { return apiUrl; }
    public void setApiUrl(String apiUrl) { this.apiUrl = apiUrl; }
    public Duration getOperationTimeout() { return operationTimeout; }
    public void setOperationTimeout(Duration operationTimeout) { this.operationTimeout = operationTimeout; }
    public int getRetryMaxAttempts() { return retryMaxAttempts; }
    public void setRetryMaxAttempts(int retryMaxAttempts) { this.retryMaxAttempts = retryMaxAttempts; }
    public Duration getRetryWaitDuration() { return retryWaitDuration; }
    public void setRetryWaitDuration(Duration retryWaitDuration) { this.retryWaitDuration = retryWaitDuration; }
    public double getRetryBackoffMultiplier() { return retryBackoffMultiplier; }
    public void setRetryBackoffMultiplier(double retryBackoffMultiplier) { this.retryBackoffMultiplier = retryBackoffMultiplier; }
    public Duration getCheckoutGracePeriod() { return checkoutGracePeriod; }
    public void setCheckoutGracePeriod(Duration checkoutGracePeriod) { this.checkoutGracePeriod = checkoutGracePeriod; }
    public Duration getHttpConnectTimeout() { return httpConnectTimeout; }
    public void setHttpConnectTimeout(Duration httpConnectTimeout) { this.httpConnectTimeout = httpConnectTimeout; }
    public Duration getHttpReadTimeout() { return httpReadTimeout; }
    public void setHttpReadTimeout(Duration httpReadTimeout) { this.httpReadTimeout = httpReadTimeout; }
    public Duration getReconciliationWindow() { return reconciliationWindow; }
    public void setReconciliationWindow(Duration reconciliationWindow) { this.reconciliationWindow = reconciliationWindow; }

    public Duration effectiveCheckoutDeadline() {
        long nanos = Math.multiplyExact(operationTimeout.toNanos(), retryMaxAttempts);
        double waitNanos = retryWaitDuration.toNanos();
        for (int retry = 1; retry < retryMaxAttempts; retry++) {
            nanos = Math.addExact(nanos, Math.round(waitNanos));
            waitNanos *= retryBackoffMultiplier;
        }
        return Duration.ofNanos(Math.addExact(nanos, checkoutGracePeriod.toNanos()));
    }
}
