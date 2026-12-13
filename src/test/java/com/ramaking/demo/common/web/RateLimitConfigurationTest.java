package com.ramaking.demo.common.web;

import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.data.redis.RedisProperties;

import java.net.ServerSocket;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

class RateLimitConfigurationTest {

    @Test
    void failsFastWhenRedisCannotBeReachedForRateLimitState() throws Exception {
        int unavailablePort;
        try (ServerSocket socket = new ServerSocket(0)) {
            unavailablePort = socket.getLocalPort();
        }

        RedisProperties properties = new RedisProperties();
        properties.setHost("127.0.0.1");
        properties.setPort(unavailablePort);
        RateLimitConfiguration configuration = new RateLimitConfiguration();
        var client = configuration.rateLimitRedisClient(properties);
        try {
            assertThatThrownBy(() -> configuration.rateLimitRedisConnection(client, properties))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessage("Redis is unreachable for rate limiting within 5 seconds");
        } finally {
            client.shutdown();
        }
    }
}
