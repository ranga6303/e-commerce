package com.ramaking.demo.integration.razorpay;

import java.util.UUID;
import java.util.concurrent.CompletableFuture;

public interface PaymentGateway {

    CompletableFuture<GatewayOrder> createGatewayOrder(long amountInPaise, UUID internalOrderId);

    boolean verifyWebhookSignature(byte[] rawBody, String signatureHeader);

    String keyId();

    record GatewayOrder(String id, long amountInPaise, String currency) {
    }
}
