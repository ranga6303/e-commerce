package com.ramaking.demo.common.exception;

public class InvalidIdempotencyKeyException extends BadRequestException {

    public InvalidIdempotencyKeyException(String message) {
        super("INVALID_IDEMPOTENCY_KEY", message);
    }
}
