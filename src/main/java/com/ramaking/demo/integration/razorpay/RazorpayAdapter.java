package com.ramaking.demo.integration.razorpay;

import io.github.resilience4j.circuitbreaker.annotation.CircuitBreaker;
import io.github.resilience4j.retry.annotation.Retry;
import io.github.resilience4j.timelimiter.annotation.TimeLimiter;
import org.json.JSONObject;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.stereotype.Component;
import okhttp3.Credentials;
import okhttp3.HttpUrl;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.io.IOException;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

@Component
@EnableConfigurationProperties(RazorpayProperties.class)
public class RazorpayAdapter implements PaymentGateway {

    private final RazorpayProperties properties;
    private final OkHttpClient httpClient;

    public RazorpayAdapter(RazorpayProperties properties) {
        this.properties = properties;
        this.httpClient = new OkHttpClient.Builder()
                .connectTimeout(properties.getHttpConnectTimeout().toMillis(), TimeUnit.MILLISECONDS)
                .readTimeout(properties.getHttpReadTimeout().toMillis(), TimeUnit.MILLISECONDS)
                .writeTimeout(properties.getHttpReadTimeout().toMillis(), TimeUnit.MILLISECONDS)
                .callTimeout(properties.getOperationTimeout().toMillis(), TimeUnit.MILLISECONDS)
                .build();
    }

    @Override
    @TimeLimiter(name = "razorpay")
    @Retry(name = "razorpay")
    @CircuitBreaker(name = "razorpay")
    public CompletableFuture<GatewayOrder> createGatewayOrder(long amountInPaise, UUID internalOrderId) {
        return CompletableFuture.supplyAsync(() -> {
            JSONObject requestJson = new JSONObject()
                        .put("amount", amountInPaise)
                        .put("currency", "INR")
                        .put("receipt", internalOrderId.toString());
            HttpUrl url = HttpUrl.get(properties.getApiUrl()).newBuilder()
                    .addPathSegments("v1/orders")
                    .build();
            Request request = new Request.Builder()
                    .url(url)
                    .header("Authorization", Credentials.basic(properties.getKeyId(), properties.getKeySecret()))
                    .header("Content-Type", "application/json")
                    .post(RequestBody.create(requestJson.toString(), MediaType.parse("application/json")))
                    .build();
            try (Response response = httpClient.newCall(request).execute()) {
                String responseBody = response.body() == null ? "" : response.body().string();
                if (response.isSuccessful()) {
                    return new GatewayOrder(new JSONObject(responseBody).getString("id"), amountInPaise, "INR");
                }
                if (response.code() >= 500) {
                    throw new PaymentGateway.GatewayAmbiguousException(
                            "Razorpay order creation outcome is unknown after HTTP " + response.code());
                }
                throw new PaymentGateway.GatewayRejectedException(
                        "Razorpay order creation rejected with HTTP " + response.code());
            } catch (IOException ex) {
                throw new PaymentGateway.GatewayAmbiguousException(
                        "Razorpay order creation outcome is unknown after transport timeout", ex);
            }
        });
    }

    @Override
    @TimeLimiter(name = "razorpay")
    @CircuitBreaker(name = "razorpay")
    public CompletableFuture<GatewayOrderLookup> findGatewayOrderByReceipt(String receipt) {
        return CompletableFuture.supplyAsync(() -> {
            HttpUrl url = HttpUrl.get(properties.getApiUrl()).newBuilder()
                    .addPathSegments("v1/orders")
                    .addQueryParameter("count", "100")
                    .build();
            Request request = new Request.Builder()
                    .url(url)
                    .header("Authorization", Credentials.basic(properties.getKeyId(), properties.getKeySecret()))
                    .get()
                    .build();
            try (Response response = httpClient.newCall(request).execute()) {
                String responseBody = response.body() == null ? "" : response.body().string();
                if (!response.isSuccessful()) {
                    throw new PaymentGateway.GatewayLookupUnavailableException(
                            "Razorpay order lookup failed with HTTP " + response.code(), null);
                }
                try {
                    JSONObject collection = new JSONObject(responseBody);
                    var items = collection.optJSONArray("items");
                    if (items == null) {
                        return GatewayOrderLookup.inconclusive();
                    }
                    for (int i = 0; i < items.length(); i++) {
                        JSONObject item = items.getJSONObject(i);
                        if (receipt.equals(item.optString("receipt"))) {
                            if (!item.has("id") || !item.has("amount")) {
                                return GatewayOrderLookup.inconclusive();
                            }
                            return GatewayOrderLookup.found(new GatewayOrder(item.getString("id"),
                                    item.getLong("amount"), item.optString("currency", "INR")));
                        }
                    }
                    // The list endpoint is paginated and does not prove that a receipt is absent.
                    return GatewayOrderLookup.inconclusive();
                } catch (org.json.JSONException | ClassCastException ex) {
                    throw new PaymentGateway.GatewayLookupUnavailableException(
                            "Razorpay order lookup returned malformed JSON", ex);
                }
            } catch (IOException ex) {
                throw new PaymentGateway.GatewayLookupUnavailableException(
                        "Razorpay order lookup is unavailable", ex);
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
