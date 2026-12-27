package com.ramaking.demo.customer.internal.service;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.UUID;

@Service
public class EmailOutboxService {
    private final JdbcTemplate jdbc;
    private final EmailSender sender;
    private final EmailBodyProtector protector;

    public EmailOutboxService(JdbcTemplate jdbc, EmailSender sender, EmailProperties emailProperties) {
        this.jdbc = jdbc;
        this.sender = sender;
        this.protector = new EmailBodyProtector(emailProperties.getEncryptionKey());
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
        // Scan in pending-index order so LIMIT stops locking after the first eligible row.
        var rows = jdbc.query("SELECT id, recipient, subject, body, message_key FROM email_outbox "
                        + "FORCE INDEX (idx_email_outbox_pending) "
                        + "WHERE sent_at IS NULL AND available_at <= NOW(6) AND attempts < 8 "
                        + "ORDER BY available_at LIMIT 1 FOR UPDATE SKIP LOCKED",
                (rs, row) -> new EmailRow(rs.getBytes("id"), rs.getString("recipient"),
                        rs.getString("subject"), rs.getString("body"), rs.getString("message_key")));
        if (rows.isEmpty()) return;
        EmailRow row = rows.getFirst();
        try {
            sender.send(row.recipient(), row.subject(), protector.decrypt(row.body()), row.messageKey());
            jdbc.update("UPDATE email_outbox SET sent_at = NOW(6), attempts = attempts + 1 WHERE id = ?",
                    row.id());
        } catch (RuntimeException ex) {
            jdbc.update("UPDATE email_outbox SET attempts = attempts + 1, last_error = ?, "
                            + "available_at = CASE WHEN attempts + 1 >= 8 "
                            + "THEN '9999-12-31 23:59:59.999999' "
                            + "ELSE DATE_ADD(NOW(6), INTERVAL LEAST(3600, POW(2, attempts + 1) * 30) SECOND) END "
                            + "WHERE id = ? AND sent_at IS NULL",
                    ex.getClass().getSimpleName(), row.id());
        }
    }

    private record EmailRow(byte[] id, String recipient, String subject, String body, String messageKey) {}
}
