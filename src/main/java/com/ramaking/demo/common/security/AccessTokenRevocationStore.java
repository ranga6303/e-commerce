package com.ramaking.demo.common.security;

import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.time.Duration;

@Component
public class AccessTokenRevocationStore {
    private final StringRedisTemplate redis;

    public AccessTokenRevocationStore(StringRedisTemplate redis) { this.redis = redis; }

    public void revokeSession(String sessionId, Duration ttl) {
        redis.opsForValue().set("auth:revoked-session:" + sessionId, "1", ttl);
    }

    public boolean isSessionRevoked(String sessionId) {
        return Boolean.TRUE.equals(redis.hasKey("auth:revoked-session:" + sessionId));
    }
}
