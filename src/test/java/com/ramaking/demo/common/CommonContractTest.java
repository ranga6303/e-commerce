package com.ramaking.demo.common;

import com.ramaking.demo.common.exception.ProblemDetailFactory;
import com.ramaking.demo.common.exception.InvalidIdempotencyKeyException;
import com.ramaking.demo.common.exception.MissingIdempotencyKeyException;
import com.ramaking.demo.common.idempotency.IdempotencyKeys;
import com.ramaking.demo.common.security.JwtProperties;
import com.ramaking.demo.common.security.JwtTokenProvider;
import com.ramaking.demo.common.web.RateLimitProperties;
import com.ramaking.demo.common.web.RequestPaths;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockHttpServletRequest;

import java.time.Duration;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class CommonContractTest {

    @AfterEach
    void clearTraceId() {
        MDC.remove("traceId");
    }

    @Test
    void rateLimitPropertiesRejectInvalidCapacityAndRefillPeriod() {
        assertThatThrownBy(() -> new RateLimitProperties(0, 1, Duration.ofMinutes(1)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("Rate-limit capacities must be positive");
        assertThatThrownBy(() -> new RateLimitProperties(1, 1, Duration.ZERO))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("Rate-limit refill period must be positive");
        assertThat(new RateLimitProperties(2, 3, Duration.ofSeconds(30)).refillPeriod())
                .isEqualTo(Duration.ofSeconds(30));
    }

    @Test
    void requestPathRemovesAConfiguredContextPathOnlyWhenItPrefixesTheUri() {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setContextPath("/shop");
        request.setRequestURI("/shop/api/v1/products");

        assertThat(RequestPaths.pathWithinApplication(request)).isEqualTo("/api/v1/products");

        request.setRequestURI("/other/api/v1/products");
        assertThat(RequestPaths.pathWithinApplication(request)).isEqualTo("/other/api/v1/products");
    }

    @Test
    void problemDetailsContainStableContractFieldsWithoutInternalDetails() {
        MDC.put("traceId", "trace-123");
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setRequestURI("/api/v1/products");

        var problem = ProblemDetailFactory.create(
                HttpStatus.BAD_REQUEST, "The request is invalid", "INVALID_REQUEST", request);

        assertThat(problem.getStatus()).isEqualTo(400);
        assertThat(problem.getTitle()).isEqualTo("Bad Request");
        assertThat(problem.getType().toString()).isEqualTo("about:blank");
        assertThat(problem.getInstance().toString()).isEqualTo("/api/v1/products");
        assertThat(problem.getProperties())
                .containsEntry("code", "INVALID_REQUEST")
                .containsEntry("traceId", "trace-123")
                .doesNotContainKey("exception")
                .doesNotContainKey("stackTrace");
    }

    @Test
    void problemDetailsIgnoreMalformedRequestUriAndBlankOptionalProperties() {
        HttpServletRequest request = new MockHttpServletRequest() {
            @Override
            public String getRequestURI() {
                return "http://[malformed";
            }
        };

        var problem = ProblemDetailFactory.create(HttpStatus.NOT_FOUND, "Not found", " ", request);

        assertThat(problem.getInstance()).isNull();
        assertThat(problem.getProperties()).isNullOrEmpty();
    }

    @Test
    void jwtTokensRoundTripAndRejectShortSigningSecrets() {
        JwtProperties properties = new JwtProperties();
        properties.setSecret("test-only-signing-secret-that-is-at-least-32-bytes");
        properties.setExpiryMinutes(5);
        JwtTokenProvider provider = new JwtTokenProvider(properties);
        UUID customerId = UUID.randomUUID();

        assertThat(provider.parseCustomerId(provider.generateToken(customerId))).isEqualTo(customerId);

        JwtProperties invalid = new JwtProperties();
        invalid.setSecret("too-short");
        assertThatThrownBy(() -> new JwtTokenProvider(invalid))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("app.jwt.secret must be at least 32 bytes");
    }

    @Test
    void idempotencyKeysTrimAndRejectMissingOversizedAndMalformedValues() {
        String valid = UUID.randomUUID().toString();
        assertThat(IdempotencyKeys.validate("  " + valid + " ")).isEqualTo(valid);

        assertThatThrownBy(() -> IdempotencyKeys.validate(null))
                .isInstanceOf(MissingIdempotencyKeyException.class);
        assertThatThrownBy(() -> IdempotencyKeys.validate("x".repeat(101)))
                .isInstanceOf(InvalidIdempotencyKeyException.class);
        assertThatThrownBy(() -> IdempotencyKeys.validate("not-a-uuid"))
                .isInstanceOf(InvalidIdempotencyKeyException.class);
    }
}
