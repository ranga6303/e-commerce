package com.ramaking.demo.common.idempotency;

import com.ramaking.demo.common.exception.InvalidIdempotencyKeyException;
import com.ramaking.demo.common.exception.MissingIdempotencyKeyException;
import jakarta.servlet.http.HttpServletRequest;

import java.util.Optional;
import java.util.UUID;

public final class IdempotencyKeys {

    public static final String HEADER = "Idempotency-Key";
    public static final String ATTRIBUTE = "com.ramaking.demo.idempotency.IdempotencyKey";
    public static final int MAX_LENGTH = 100;

    private IdempotencyKeys() {
    }

    public static String validate(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new MissingIdempotencyKeyException();
        }
        String key = raw.trim();
        if (key.length() > MAX_LENGTH) {
            throw new InvalidIdempotencyKeyException("Idempotency-Key must be at most 100 characters");
        }
        try {
            UUID.fromString(key);
        } catch (IllegalArgumentException ex) {
            throw new InvalidIdempotencyKeyException("Idempotency-Key must be a UUID");
        }
        return key;
    }

    public static Optional<String> current(HttpServletRequest request) {
        Object value = request.getAttribute(ATTRIBUTE);
        if (value instanceof String key && !key.isBlank()) {
            return Optional.of(key);
        }
        return Optional.empty();
    }

    public static String require(HttpServletRequest request) {
        return current(request).orElseThrow(MissingIdempotencyKeyException::new);
    }
}
