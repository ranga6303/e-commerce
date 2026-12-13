package com.ramaking.demo.customer.internal.service;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import com.ramaking.demo.common.security.JwtProperties;

import java.time.Instant;
import java.util.UUID;

@Service
public class EmailOutboxService {
    private final JdbcTemplate jdbc;
    private final EmailSender sender;
    private final EmailBodyProtector protector;

    public EmailOutboxService(JdbcTemplate jdbc, EmailSender sender, JwtProperties jwtProperties) {
        this.jdbc = jdbc;
        this.sender = sender;
        this.protector = new EmailBodyProtector(jwtProperties);
    }

    @Transactional
    public void enqueue(String recipient, String subject, String body, String key) {
        jdbc.update("INSERT INTO email_outbox (id, recipient, subject, body, message_key, available_at) "
                        + "VALUES (UUID_TO_BIN(?), ?, ?, ?, ?, ?)",
                UUID.randomUUID().toString(), recipient, subject, protector.encrypt(body), key, Instant.now());
    }

    @Scheduled(fixedDelayString = "${app.email.delivery-interval:5s}")
    @Transactional
    public void deliverOne() {
        var rows = jdbc.query("SELECT id, recipient, subject, body FROM email_outbox "
                        + "WHERE sent_at IS NULL AND available_at <= NOW(6) ORDER BY created_at LIMIT 1",
                (rs, row) -> new EmailRow(rs.getBytes("id"), rs.getString("recipient"),
                        rs.getString("subject"), rs.getString("body")));
        if (rows.isEmpty()) return;
        EmailRow row = rows.getFirst();
        try {
            sender.send(row.recipient(), row.subject(), protector.decrypt(row.body()));
            jdbc.update("UPDATE email_outbox SET sent_at = NOW(6), attempts = attempts + 1 WHERE id = ?",
                    row.id());
        } catch (RuntimeException ex) {
            jdbc.update("UPDATE email_outbox SET attempts = attempts + 1, last_error = ?, "
                            + "available_at = DATE_ADD(NOW(6), INTERVAL 30 SECOND) WHERE id = ?",
                    ex.getClass().getSimpleName(), row.id());
        }
    }

    private record EmailRow(byte[] id, String recipient, String subject, String body) {}
}
