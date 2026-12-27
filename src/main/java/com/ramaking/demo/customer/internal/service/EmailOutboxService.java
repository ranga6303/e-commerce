package com.ramaking.demo.customer.internal.service;

import org.springframework.jdbc.core.JdbcTemplate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.UUID;

@Service
public class EmailOutboxService {
    private static final Logger log = LoggerFactory.getLogger(EmailOutboxService.class);
    private final boolean smtp;
    private final JdbcTemplate jdbc;
    private final EmailSender sender;
    private final EmailBodyProtector protector;

    public EmailOutboxService(JdbcTemplate jdbc, EmailSender sender, EmailProperties emailProperties) {
        this.jdbc = jdbc;
        this.sender = sender;
        this.smtp = "smtp".equalsIgnoreCase(emailProperties.getProvider());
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
        var rows = jdbc.query("SELECT BIN_TO_UUID(id), recipient, subject, body, message_key, attempts FROM email_outbox "
                        + "FORCE INDEX (idx_email_outbox_pending) "
                        + "WHERE sent_at IS NULL AND available_at <= NOW(6) AND attempts < 8 "
                        + "ORDER BY available_at LIMIT 1 FOR UPDATE SKIP LOCKED",
                (rs, row) -> new EmailRow(rs.getString(1), rs.getString("recipient"),
                        rs.getString("subject"), rs.getString("body"), rs.getString("message_key"),
                        rs.getInt("attempts") + 1));
        if (rows.isEmpty()) return;
        EmailRow row = rows.getFirst();
        String body;
        try {
            body = protector.decrypt(row.body());
        } catch (IllegalStateException ex) {
            recordFailure(row, "PAYLOAD_DECRYPTION_FAILURE");
            return;
        }
        try {
            sender.send(row.recipient(), row.subject(), body, row.messageKey());
        } catch (RuntimeException ex) {
            recordFailure(row, ex instanceof SmtpFailure failure ? failure.kind.name() : "OTHER_PROVIDER_FAILURE");
            return;
        }
        if (smtp) {
            log.atInfo().addKeyValue("outboxId", row.id()).addKeyValue("attempt", row.attempt())
                    .addKeyValue("recovered", row.attempt() > 1).log("SMTP submission accepted");
        }
        jdbc.update("UPDATE email_outbox SET sent_at = NOW(6), attempts = attempts + 1, last_error = NULL "
                + "WHERE id = UUID_TO_BIN(?)", row.id());
    }

    private void recordFailure(EmailRow row, String classification) {
        jdbc.update("UPDATE email_outbox SET attempts = attempts + 1, last_error = ?, "
                            + "available_at = CASE WHEN attempts + 1 >= 8 "
                            + "THEN '9999-12-31 23:59:59.999999' "
                            + "ELSE DATE_ADD(NOW(6), INTERVAL LEAST(3600, POW(2, attempts + 1) * 30) SECOND) END "
                            + "WHERE id = UUID_TO_BIN(?) AND sent_at IS NULL", classification, row.id());
        String next = jdbc.queryForObject("SELECT IF(YEAR(available_at) = 9999, 'exhausted', "
                + "CAST(available_at AS CHAR)) FROM email_outbox WHERE id = UUID_TO_BIN(?)", String.class, row.id());
        log.atWarn().addKeyValue("outboxId", row.id()).addKeyValue("attempt", row.attempt())
                .addKeyValue("failure", classification).addKeyValue("nextRetry", next)
                .log("Email outbox attempt failed");
    }

    private record EmailRow(String id, String recipient, String subject, String body, String messageKey, int attempt) {}
}
