package com.ramaking.demo.common.web;

import com.ramaking.demo.common.exception.InvalidCursorException;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;

/**
 * Keyset cursor utilities for {@code (created_at, id)} pagination. Callers fetch {@code limit + 1} rows.
 */
public final class KeysetCursor {

    public record Position(Instant createdAt, UUID id) {
    }

    private static final Base64.Encoder ENCODER = Base64.getUrlEncoder().withoutPadding();
    private static final Base64.Decoder DECODER = Base64.getUrlDecoder();

    private KeysetCursor() {
    }

    public static int limit(Integer requested, int defaultLimit, int maxLimit) {
        if (requested == null) {
            return defaultLimit;
        }
        if (requested < 1) {
            throw new InvalidCursorException();
        }
        return Math.min(requested, maxLimit);
    }

    public static String encode(Instant createdAt, UUID id) {
        String payload = createdAt.toString() + "|" + id;
        return ENCODER.encodeToString(payload.getBytes(StandardCharsets.UTF_8));
    }

    public static Optional<Position> decode(String cursor) {
        if (cursor == null || cursor.isBlank()) {
            return Optional.empty();
        }
        try {
            String raw = new String(DECODER.decode(cursor), StandardCharsets.UTF_8);
            int separator = raw.lastIndexOf('|');
            if (separator <= 0 || separator == raw.length() - 1) {
                throw new InvalidCursorException();
            }
            Instant createdAt = Instant.parse(raw.substring(0, separator));
            UUID id = UUID.fromString(raw.substring(separator + 1));
            return Optional.of(new Position(createdAt, id));
        } catch (InvalidCursorException ex) {
            throw ex;
        } catch (RuntimeException ex) {
            throw new InvalidCursorException();
        }
    }

    public static <T> CursorPage<T> page(List<T> rows, int limit, Function<T, Instant> createdAt, Function<T, UUID> id) {
        if (limit < 1) {
            throw new IllegalArgumentException("limit must be positive");
        }
        boolean hasNext = rows.size() > limit;
        List<T> items = hasNext ? rows.subList(0, limit) : rows;
        String nextCursor = null;
        if (hasNext && !items.isEmpty()) {
            T last = items.get(items.size() - 1);
            nextCursor = encode(createdAt.apply(last), id.apply(last));
        }
        return new CursorPage<>(items, nextCursor, hasNext);
    }
}
