package com.ramaking.demo.common.security;

import io.jsonwebtoken.Claims;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import org.springframework.stereotype.Component;

import javax.crypto.SecretKey;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Date;
import java.util.UUID;

@Component
public class JwtTokenProvider {

    private final SecretKey secretKey;
    private final long expiryMillis;
    private final String issuer;
    private final String audience;

    public JwtTokenProvider(JwtProperties properties) {
        byte[] secretBytes = properties.getSecret().getBytes(StandardCharsets.UTF_8);
        if (secretBytes.length < 32) {
            throw new IllegalStateException("app.jwt.secret must be at least 32 bytes");
        }
        this.secretKey = Keys.hmacShaKeyFor(secretBytes);
        this.expiryMillis = properties.getExpiryMinutes() * 60_000L;
        this.issuer = properties.getIssuer();
        this.audience = properties.getAudience();
    }

    public String generateToken(UUID customerId) {
        return generateAccessToken(customerId, null);
    }

    public String generateAccessToken(UUID customerId, UUID sessionId) {
        Instant issuedAt = Instant.now();
        var builder = Jwts.builder()
                .subject(customerId.toString())
                .issuer(issuer)
                .audience().add(audience).and()
                .id(UUID.randomUUID().toString())
                .issuedAt(Date.from(issuedAt))
                .expiration(Date.from(issuedAt.plusMillis(expiryMillis)));
        if (sessionId != null) builder.claim("sid", sessionId.toString());
        return builder.signWith(secretKey).compact();
    }

    public UUID parseCustomerId(String token) {
        Claims claims = parseClaims(token);
        return claims.getSubject() == null ? null : UUID.fromString(claims.getSubject());
    }

    public Claims parseClaims(String token) {
        return Jwts.parser()
                .verifyWith(secretKey)
                .requireIssuer(issuer)
                .requireAudience(audience)
                .build()
                .parseSignedClaims(token)
                .getPayload();
    }
}
