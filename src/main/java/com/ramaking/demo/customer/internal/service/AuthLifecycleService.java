package com.ramaking.demo.customer.internal.service;

import com.ramaking.demo.common.exception.UnauthorizedException;
import com.ramaking.demo.common.exception.BadRequestException;
import com.ramaking.demo.customer.internal.entity.Customer;
import com.ramaking.demo.customer.internal.repository.CustomerRepository;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.UUID;

@Service
public class AuthLifecycleService {
    private final JdbcTemplate jdbc;
    private final CustomerRepository customers;
    private final PasswordEncoder encoder;
    private final AuthSessionService sessions;
    private final EmailOutboxService emailOutbox;
    private final EmailProperties emailProperties;
    private final AuthenticationProperties properties;

    public AuthLifecycleService(JdbcTemplate jdbc, CustomerRepository customers, PasswordEncoder encoder,
                                AuthSessionService sessions, EmailOutboxService emailOutbox,
                                EmailProperties emailProperties, AuthenticationProperties properties) {
        this.jdbc = jdbc; this.customers = customers; this.encoder = encoder; this.sessions = sessions;
        this.emailOutbox = emailOutbox; this.emailProperties = emailProperties; this.properties = properties;
    }

    @Transactional
    public void verify(String rawToken) {
        var rows = jdbc.query("SELECT BIN_TO_UUID(customer_id), expires_at, consumed_at FROM email_verification_tokens "
                        + "WHERE token_hash = ? FOR UPDATE",
                (rs, row) -> new Token(UUID.fromString(rs.getString(1)), rs.getTimestamp(2).toInstant(),
                        rs.getTimestamp(3) == null ? null : rs.getTimestamp(3).toInstant()), TokenGenerator.hash(rawToken));
        if (rows.isEmpty() || rows.getFirst().consumedAt() != null || rows.getFirst().expiresAt().isBefore(Instant.now())) {
            throw new UnauthorizedException("Invalid or expired verification token");
        }
        Token token = rows.getFirst();
        jdbc.update("UPDATE email_verification_tokens SET consumed_at = NOW(6) WHERE token_hash = ? AND consumed_at IS NULL",
                TokenGenerator.hash(rawToken));
        jdbc.update("UPDATE customers SET email_verified = TRUE WHERE id = UUID_TO_BIN(?)", token.customerId().toString());
    }

    @Transactional
    public void resend(String email) {
        customers.findByEmail(normalize(email)).ifPresent(customer -> {
            String raw = TokenGenerator.raw();
            jdbc.update("UPDATE email_verification_tokens SET consumed_at = NOW(6) WHERE customer_id = UUID_TO_BIN(?) AND consumed_at IS NULL",
                    customer.getId().toString());
            jdbc.update("INSERT INTO email_verification_tokens (id, customer_id, token_hash, expires_at) VALUES "
                            + "(UUID_TO_BIN(?), UUID_TO_BIN(?), ?, ?)", UUID.randomUUID().toString(), customer.getId().toString(),
                    TokenGenerator.hash(raw), Instant.now().plus(properties.getVerificationTokenLifetime()));
            emailOutbox.enqueue(customer.getEmail(), "Verify your email",
                    emailProperties.getPublicBaseUrl() + emailProperties.getVerificationPath() + "?token=" + raw,
                    "verify:" + customer.getId() + ":" + UUID.randomUUID());
        });
    }

    @Transactional
    public void requestReset(String email) {
        customers.findByEmail(normalize(email)).ifPresent(customer -> {
            String raw = TokenGenerator.raw();
            jdbc.update("UPDATE password_reset_tokens SET consumed_at = NOW(6) WHERE customer_id = UUID_TO_BIN(?) AND consumed_at IS NULL",
                    customer.getId().toString());
            jdbc.update("INSERT INTO password_reset_tokens (id, customer_id, token_hash, expires_at) VALUES "
                            + "(UUID_TO_BIN(?), UUID_TO_BIN(?), ?, ?)", UUID.randomUUID().toString(), customer.getId().toString(),
                    TokenGenerator.hash(raw), Instant.now().plus(properties.getPasswordResetTokenLifetime()));
            emailOutbox.enqueue(customer.getEmail(), "Reset your password",
                    emailProperties.getPublicBaseUrl() + emailProperties.getPasswordResetPath() + "?token=" + raw,
                    "reset:" + customer.getId() + ":" + UUID.randomUUID());
        });
    }

    @Transactional
    public void reset(String rawToken, String password) {
        CustomerAuthService.validatePasswordForWrite(password);
        var rows = jdbc.query("SELECT BIN_TO_UUID(customer_id), expires_at, consumed_at FROM password_reset_tokens "
                        + "WHERE token_hash = ? FOR UPDATE",
                (rs, row) -> new Token(UUID.fromString(rs.getString(1)), rs.getTimestamp(2).toInstant(),
                        rs.getTimestamp(3) == null ? null : rs.getTimestamp(3).toInstant()), TokenGenerator.hash(rawToken));
        if (rows.isEmpty() || rows.getFirst().consumedAt() != null || rows.getFirst().expiresAt().isBefore(Instant.now())) {
            throw new UnauthorizedException("Invalid or expired password reset token");
        }
        Token token = rows.getFirst();
        jdbc.update("UPDATE password_reset_tokens SET consumed_at = NOW(6) WHERE token_hash = ? AND consumed_at IS NULL",
                TokenGenerator.hash(rawToken));
        jdbc.update("UPDATE customers SET password_hash = ? WHERE id = UUID_TO_BIN(?)", encoder.encode(password), token.customerId().toString());
        sessions.revokeAll(token.customerId());
    }

    private static String normalize(String email) { return email.trim().toLowerCase(java.util.Locale.ROOT); }
    private record Token(UUID customerId, Instant expiresAt, Instant consumedAt) {}
}
