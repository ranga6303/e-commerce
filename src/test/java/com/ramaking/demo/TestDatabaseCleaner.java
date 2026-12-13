package com.ramaking.demo;

import org.springframework.jdbc.core.JdbcTemplate;

import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;

import static org.assertj.core.api.Assertions.assertThat;

/** Shared integration-test cleanup; callers must drain after-commit listeners first. */
public final class TestDatabaseCleaner {

    private static final long EVENT_DRAIN_TIMEOUT_NANOS = TimeUnit.SECONDS.toNanos(5);

    private TestDatabaseCleaner() {
    }

    public static void clean(JdbcTemplate jdbcTemplate) {
        awaitEventDelivery(jdbcTemplate);

        // Delete children before parents. processed_webhook_events references payments;
        // order_items and cart_items reference orders/carts and products.
        jdbcTemplate.update("DELETE FROM processed_webhook_events");
        jdbcTemplate.update("DELETE FROM event_publication");
        jdbcTemplate.update("DELETE FROM event_publication_archive");
        jdbcTemplate.update("DELETE FROM financial_reconciliation_audit");
        jdbcTemplate.update("DELETE FROM paid_order_cart_consumption");
        jdbcTemplate.update("DELETE FROM email_outbox");
        jdbcTemplate.update("DELETE FROM email_verification_tokens");
        jdbcTemplate.update("DELETE FROM password_reset_tokens");
        jdbcTemplate.update("DELETE FROM auth_sessions");
        jdbcTemplate.update("DELETE FROM payments");
        jdbcTemplate.update("DELETE FROM order_items");
        jdbcTemplate.update("DELETE FROM orders");
        jdbcTemplate.update("DELETE FROM cart_items");
        jdbcTemplate.update("DELETE FROM shopping_carts");
        jdbcTemplate.update("DELETE FROM products");
        jdbcTemplate.update("DELETE FROM customers");
    }

    private static void awaitEventDelivery(JdbcTemplate jdbcTemplate) {
        long deadline = System.nanoTime() + EVENT_DRAIN_TIMEOUT_NANOS;
        while (pendingPublicationCount(jdbcTemplate) != 0 && System.nanoTime() < deadline) {
            LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(10));
        }
        assertThat(pendingPublicationCount(jdbcTemplate))
                .as("Spring Modulith event publications must be complete before fixture cleanup")
                .isZero();
    }

    private static long pendingPublicationCount(JdbcTemplate jdbcTemplate) {
        return jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM event_publication WHERE completion_date IS NULL", Long.class);
    }
}
