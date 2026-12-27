package com.ramaking.demo;

import com.ramaking.demo.common.security.JwtTokenProvider;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.UUID;

public final class TestSessions {
    private TestSessions() {}

    public static String bearer(JdbcTemplate jdbc, JwtTokenProvider jwt, UUID customer) {
        UUID session = UUID.randomUUID();
        jdbc.update("INSERT INTO auth_sessions (id, customer_id, family_id, refresh_token_hash, expires_at) "
                        + "VALUES (UUID_TO_BIN(?), UUID_TO_BIN(?), UUID_TO_BIN(?), SHA2(UUID(), 256), "
                        + "NOW() + INTERVAL 1 DAY)", session.toString(), customer.toString(), session.toString());
        return "Bearer " + jwt.generateAccessToken(customer, session);
    }
}
