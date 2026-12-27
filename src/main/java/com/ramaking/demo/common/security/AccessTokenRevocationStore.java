package com.ramaking.demo.common.security;

import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Duration;

@Component
public class AccessTokenRevocationStore {
    private static final Logger log = LoggerFactory.getLogger(AccessTokenRevocationStore.class);
    private final StringRedisTemplate redis;
    private final JdbcTemplate jdbc;

    public AccessTokenRevocationStore(StringRedisTemplate redis, JdbcTemplate jdbc) {
        this.redis = redis;
        this.jdbc = jdbc;
    }

    public void revokeSession(String sessionId, Duration ttl) {
        try {
            redis.opsForValue().set("auth:revoked-session:" + sessionId, "1", ttl);
        } catch (RuntimeException ex) {
            // The MySQL revoked_at marker is authoritative. Redis is an acceleration
            // layer and may be repopulated by a later request or restart.
            log.warn("Unable to publish session revocation to Redis sessionId={}", sessionId, ex);
        }
    }

    public boolean isSessionRevoked(String sessionId) {
        try {
            if (Boolean.TRUE.equals(redis.hasKey("auth:revoked-session:" + sessionId))) return true;
        } catch (RuntimeException ignored) {
            // MySQL remains the durable source of truth during a Redis outage.
        }
        return Boolean.TRUE.equals(jdbc.queryForObject(
                "SELECT EXISTS (SELECT 1 FROM auth_sessions WHERE id = UUID_TO_BIN(?) "
                        + "AND (revoked_at IS NOT NULL OR expires_at <= NOW(6)))",
                Boolean.class, sessionId));
    }
}
