package com.ramaking.demo.common.web;

import io.github.bucket4j.Bandwidth;
import io.github.bucket4j.Bucket;
import io.github.bucket4j.BucketConfiguration;
import io.github.bucket4j.Refill;
import io.github.bucket4j.distributed.proxy.ProxyManager;
import io.lettuce.core.ClientOptions;
import io.lettuce.core.RedisURI;
import io.lettuce.core.RedisClient;
import io.lettuce.core.SocketOptions;
import io.lettuce.core.TimeoutOptions;
import io.lettuce.core.api.StatefulRedisConnection;
import io.lettuce.core.codec.ByteArrayCodec;
import io.lettuce.core.codec.RedisCodec;
import io.lettuce.core.protocol.ProtocolVersion;
import org.springframework.boot.autoconfigure.data.redis.RedisProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Lazy;
import org.springframework.boot.context.properties.EnableConfigurationProperties;

import java.time.Duration;
import java.util.concurrent.TimeUnit;

@Configuration
@EnableConfigurationProperties(RateLimitProperties.class)
public class RateLimitConfiguration {

    RedisClient rateLimitRedisClient(RedisProperties redisProperties) {
        return rateLimitRedisClient(redisProperties,
                new RateLimitProperties(100, 5, 20, Duration.ofMinutes(1)));
    }

    @Bean(destroyMethod = "shutdown")
    RedisClient rateLimitRedisClient(RedisProperties redisProperties, RateLimitProperties rateLimitProperties) {
        String host = "localhost".equalsIgnoreCase(redisProperties.getHost())
                ? "127.0.0.1"
                : redisProperties.getHost();

        RedisURI.Builder uriBuilder = RedisURI.builder()
                .withHost(host)
                .withPort(redisProperties.getPort())
                .withDatabase(redisProperties.getDatabase())
                .withSsl(redisProperties.getSsl().isEnabled());
        if (redisProperties.getUsername() != null && redisProperties.getPassword() != null) {
            uriBuilder.withAuthentication(redisProperties.getUsername(), redisProperties.getPassword());
        } else if (redisProperties.getPassword() != null) {
            uriBuilder.withPassword(redisProperties.getPassword());
        }

        RedisClient client = RedisClient.create(uriBuilder.build());
        client.setOptions(ClientOptions.builder()
                .socketOptions(SocketOptions.builder()
                        .connectTimeout(rateLimitProperties.connectionTimeout())
                        .build())
                .timeoutOptions(TimeoutOptions.builder()
                        .timeoutCommands()
                        .fixedTimeout(rateLimitProperties.commandTimeout())
                        .build())
                .disconnectedBehavior(ClientOptions.DisconnectedBehavior.REJECT_COMMANDS)
                .protocolVersion(ProtocolVersion.RESP2)
                .build());
        return client;
    }

    @Bean(destroyMethod = "close")
    StatefulRedisConnection<byte[], byte[]> rateLimitRedisConnection(
            RedisClient rateLimitRedisClient, RedisProperties redisProperties) {
        String host = "localhost".equalsIgnoreCase(redisProperties.getHost())
                ? "127.0.0.1"
                : redisProperties.getHost();
        RedisURI.Builder uriBuilder = RedisURI.builder()
                .withHost(host)
                .withPort(redisProperties.getPort())
                .withDatabase(redisProperties.getDatabase())
                .withSsl(redisProperties.getSsl().isEnabled());
        if (redisProperties.getUsername() != null && redisProperties.getPassword() != null) {
            uriBuilder.withAuthentication(redisProperties.getUsername(), redisProperties.getPassword());
        } else if (redisProperties.getPassword() != null) {
            uriBuilder.withPassword(redisProperties.getPassword());
        }

        try {
            return rateLimitRedisClient
                    .connectAsync(RedisCodec.of(ByteArrayCodec.INSTANCE, ByteArrayCodec.INSTANCE), uriBuilder.build())
                    .toCompletableFuture()
                    .get(5, TimeUnit.SECONDS);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while connecting to Redis for rate limiting", exception);
        } catch (Exception exception) {
            throw new IllegalStateException("Redis is unreachable for rate limiting within 5 seconds", exception);
        }
    }

    @Bean
    @Lazy
    ProxyManager<byte[]> rateLimitProxyManager(
            StatefulRedisConnection<byte[], byte[]> rateLimitRedisConnection) {
        return io.github.bucket4j.redis.lettuce.cas.LettuceBasedProxyManager.builderFor(rateLimitRedisConnection)
                .withExpirationStrategy(io.github.bucket4j.distributed.ExpirationAfterWriteStrategy
                        .basedOnTimeForRefillingBucketUpToMax(Duration.ofMinutes(2)))
                .build();
    }

    @Bean
    @Lazy
    RateLimitFilter rateLimitFilter(ProxyManager<byte[]> rateLimitProxyManager,
                                    StatefulRedisConnection<byte[], byte[]> rateLimitRedisConnection,
                                    RateLimitProperties rateLimitProperties,
                                    com.ramaking.demo.common.exception.ProblemDetailWriter problemDetailWriter) {
        return new RateLimitFilter(rateLimitProxyManager, rateLimitProperties, problemDetailWriter,
                rateLimitRedisConnection.sync()::ping);
    }

    static BucketConfiguration tokensPerMinute(int capacity, Duration refillPeriod) {
        return BucketConfiguration.builder()
                .addLimit(Bandwidth.classic(capacity, Refill.greedy(capacity, refillPeriod)))
                .build();
    }

    static Bucket bucket(ProxyManager<byte[]> proxyManager, byte[] key, BucketConfiguration configuration) {
        return proxyManager.builder().build(key, () -> configuration);
    }
}
