package com.ramaking.demo.common.exception;

public class MissingIdempotencyKeyException extends BadRequestException {

    public MissingIdempotencyKeyException() {
        super("MISSING_IDEMPOTENCY_KEY", "Idempotency-Key header is required");
    }
}
