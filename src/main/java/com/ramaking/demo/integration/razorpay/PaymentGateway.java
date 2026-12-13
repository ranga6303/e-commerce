package com.ramaking.demo.integration.razorpay;

import java.util.UUID;
import java.util.concurrent.CompletableFuture;

public interface PaymentGateway {

    CompletableFuture<GatewayOrder> createGatewayOrder(long amountInPaise, UUID internalOrderId);

    CompletableFuture<GatewayOrderLookup> findGatewayOrderByReceipt(String receipt);

    boolean verifyWebhookSignature(byte[] rawBody, String signatureHeader);

    String keyId();

    record GatewayOrder(String id, long amountInPaise, String currency) {
    }

    record GatewayOrderLookup(java.util.Optional<GatewayOrder> order, boolean authoritativeAbsence) {
        public static GatewayOrderLookup found(GatewayOrder order) {
            return new GatewayOrderLookup(java.util.Optional.of(order), false);
        }

        public static GatewayOrderLookup inconclusive() {
            return new GatewayOrderLookup(java.util.Optional.empty(), false);
        }

        public static GatewayOrderLookup authoritativeAbsenceResult() {
            return new GatewayOrderLookup(java.util.Optional.empty(), true);
        }
    }

    class GatewayRejectedException extends RuntimeException {
        public GatewayRejectedException(String message) { super(message); }
    }

    class GatewayAmbiguousException extends RuntimeException {
        public GatewayAmbiguousException(String message, Throwable cause) { super(message, cause); }
        public GatewayAmbiguousException(String message) { super(message); }
    }

    class GatewayLookupUnavailableException extends RuntimeException {
        public GatewayLookupUnavailableException(String message, Throwable cause) { super(message, cause); }
    }
}
