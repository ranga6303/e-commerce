package com.ramaking.demo.integration.razorpay;

import com.razorpay.Order;
import com.razorpay.RazorpayClient;
import com.razorpay.RazorpayException;
import io.github.resilience4j.circuitbreaker.annotation.CircuitBreaker;
import io.github.resilience4j.retry.annotation.Retry;
import io.github.resilience4j.timelimiter.annotation.TimeLimiter;
import org.json.JSONObject;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.stereotype.Component;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

@Component
@EnableConfigurationProperties(RazorpayProperties.class)
public class RazorpayAdapter implements PaymentGateway {

    private final RazorpayProperties properties;

    public RazorpayAdapter(RazorpayProperties properties) {
        this.properties = properties;
    }

    @Override
    @TimeLimiter(name = "razorpay")
    @Retry(name = "razorpay")
    @CircuitBreaker(name = "razorpay")
    public CompletableFuture<GatewayOrder> createGatewayOrder(long amountInPaise, UUID internalOrderId) {
        return CompletableFuture.supplyAsync(() -> {
            try {
                RazorpayClient client = new RazorpayClient(properties.getKeyId(), properties.getKeySecret());
                JSONObject request = new JSONObject()
                        .put("amount", amountInPaise)
                        .put("currency", "INR")
                        .put("receipt", internalOrderId.toString());
                Order order = client.orders.create(request);
                return new GatewayOrder(order.get("id"), amountInPaise, "INR");
            } catch (RazorpayException ex) {
                throw new IllegalStateException("Razorpay order creation failed", ex);
            }
        });
    }

    @Override
    public boolean verifyWebhookSignature(byte[] rawBody, String signatureHeader) {
        if (rawBody == null || signatureHeader == null || signatureHeader.isBlank()) {
            return false;
        }
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(properties.getWebhookSecret().getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            byte[] expected = mac.doFinal(rawBody);
            byte[] supplied = hexToBytes(signatureHeader.trim());
            return MessageDigest.isEqual(expected, supplied);
        } catch (Exception ex) {
            return false;
        }
    }

    @Override
    public String keyId() {
        return properties.getKeyId();
    }

    private static byte[] hexToBytes(String value) {
        if ((value.length() & 1) != 0) {
            return new byte[0];
        }
        byte[] result = new byte[value.length() / 2];
        for (int i = 0; i < value.length(); i += 2) {
            int high = Character.digit(value.charAt(i), 16);
            int low = Character.digit(value.charAt(i + 1), 16);
            if (high < 0 || low < 0) {
                return new byte[0];
            }
            result[i / 2] = (byte) ((high << 4) + low);
        }
        return result;
    }
}
