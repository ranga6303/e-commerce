package com.ramaking.demo.customer.internal.service;

import com.ramaking.demo.common.exception.UnauthorizedException;
import com.ramaking.demo.common.security.AccessTokenRevocationStore;
import com.ramaking.demo.common.security.JwtTokenProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.UUID;

@Service
public class AuthSessionService {
    private final JdbcTemplate jdbc;
    private final JwtTokenProvider jwt;
    private final AuthenticationProperties properties;
    private final AccessTokenRevocationStore revocations;

    public AuthSessionService(JdbcTemplate jdbc, JwtTokenProvider jwt, AuthenticationProperties properties,
                              AccessTokenRevocationStore revocations) {
        this.jdbc = jdbc;
        this.jwt = jwt;
        this.properties = properties;
        this.revocations = revocations;
    }

    @Transactional
    public AuthResponse create(UUID customerId) {
        return create(customerId, UUID.randomUUID());
    }

    private AuthResponse create(UUID customerId, UUID familyId) {
        UUID sessionId = UUID.randomUUID();
        String refresh = TokenGenerator.raw();
        Instant expires = Instant.now().plus(properties.getRefreshTokenLifetime());
        jdbc.update("INSERT INTO auth_sessions (id, customer_id, family_id, refresh_token_hash, expires_at) "
                        + "VALUES (UUID_TO_BIN(?), UUID_TO_BIN(?), UUID_TO_BIN(?), ?, ?)",
                sessionId.toString(), customerId.toString(), familyId.toString(), TokenGenerator.hash(refresh), expires);
        return new AuthResponse(jwt.generateAccessToken(customerId, sessionId), customerId, refresh);
    }

    @Transactional(noRollbackFor = RefreshReplay.class)
    public AuthResponse rotate(String refreshToken) {
        if (refreshToken == null || refreshToken.isBlank()) throw invalid();
        var rows = jdbc.query("SELECT BIN_TO_UUID(id), BIN_TO_UUID(customer_id), expires_at, revoked_at, BIN_TO_UUID(family_id) "
                        + "FROM auth_sessions WHERE refresh_token_hash = ? FOR UPDATE",
                (rs, row) -> new Session(UUID.fromString(rs.getString(1)), UUID.fromString(rs.getString(2)),
                        rs.getTimestamp(3).toInstant(), rs.getTimestamp(4) == null ? null : rs.getTimestamp(4).toInstant(),
                        UUID.fromString(rs.getString(5))),
                TokenGenerator.hash(refreshToken));
        if (rows.isEmpty()) throw invalid();
        Session session = rows.getFirst();
        if (session.revokedAt() != null) {
            var active = jdbc.queryForList("SELECT BIN_TO_UUID(id) FROM auth_sessions "
                            + "WHERE family_id = UUID_TO_BIN(?) AND revoked_at IS NULL FOR UPDATE",
                    String.class, session.familyId().toString());
            jdbc.update("UPDATE auth_sessions SET revoked_at = NOW(6) "
                    + "WHERE family_id = UUID_TO_BIN(?) AND revoked_at IS NULL", session.familyId().toString());
            for (String id : active) revocations.revokeSession(id, properties.getRefreshTokenLifetime());
            throw new RefreshReplay();
        }
        if (session.expiresAt().isBefore(Instant.now())) throw invalid();
        jdbc.update("UPDATE auth_sessions SET revoked_at = NOW(6), last_used_at = NOW(6) WHERE id = UUID_TO_BIN(?)",
                session.id().toString());
        // The access token issued with this refresh session must stop working as
        // soon as rotation consumes the refresh token. MySQL is authoritative if
        // Redis publication is unavailable.
        revocations.revokeSession(session.id().toString(), properties.getRefreshTokenLifetime());
        return create(session.customerId(), session.familyId());
    }

    @Transactional
    public void revoke(String refreshToken, UUID customerId) {
        if (refreshToken == null || refreshToken.isBlank()) return;
        var ids = jdbc.queryForList("SELECT BIN_TO_UUID(id) FROM auth_sessions WHERE refresh_token_hash = ? "
                        + "AND customer_id = UUID_TO_BIN(?) AND revoked_at IS NULL", String.class,
                TokenGenerator.hash(refreshToken), customerId.toString());
        jdbc.update("UPDATE auth_sessions SET revoked_at = NOW(6) WHERE refresh_token_hash = ? AND customer_id = UUID_TO_BIN(?)",
                TokenGenerator.hash(refreshToken), customerId.toString());
        for (String id : ids) revocations.revokeSession(id, properties.getRefreshTokenLifetime());
    }

    @Transactional
    public void revokeAll(UUID customerId) {
        var sessions = jdbc.queryForList("SELECT BIN_TO_UUID(id) FROM auth_sessions "
                        + "WHERE customer_id = UUID_TO_BIN(?) AND revoked_at IS NULL AND expires_at > NOW(6)",
                String.class, customerId.toString());
        jdbc.update("UPDATE auth_sessions SET revoked_at = NOW(6) WHERE customer_id = UUID_TO_BIN(?) AND revoked_at IS NULL",
                customerId.toString());
        for (String id : sessions) revocations.revokeSession(id, properties.getRefreshTokenLifetime());
    }

    private record Session(UUID id, UUID customerId, Instant expiresAt, Instant revokedAt, UUID familyId) {}

    // Return 401 while committing the revocation. Other rotation failures still roll back.
    private static final class RefreshReplay extends UnauthorizedException {
        RefreshReplay() { super("Invalid or expired refresh token"); }
    }

    private static UnauthorizedException invalid() {
        return new UnauthorizedException("Invalid or expired refresh token");
    }
}
