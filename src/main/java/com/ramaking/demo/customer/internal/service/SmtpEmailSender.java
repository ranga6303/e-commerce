package com.ramaking.demo.customer.internal.service;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.MimeMessageHelper;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name = "app.email.provider", havingValue = "smtp")
public class SmtpEmailSender implements EmailSender {
    private final JavaMailSender mail;
    private final EmailProperties properties;

    public SmtpEmailSender(JavaMailSender mail, EmailProperties properties) {
        this.mail = mail;
        this.properties = properties;
    }

    @Override
    public void send(String recipient, String subject, String body) {
        send(recipient, subject, body, null);
    }

    @Override
    public void send(String recipient, String subject, String body, String messageKey) {
        try {
            var message = mail.createMimeMessage();
            var helper = new MimeMessageHelper(message, false);
            helper.setFrom(properties.getFromAddress());
            helper.setTo(recipient);
            helper.setSubject(subject);
            helper.setText(body, false);
            if (messageKey != null) message.setHeader("X-Message-Key", messageKey);
            mail.send(message);
        } catch (org.springframework.mail.MailException | jakarta.mail.MessagingException ex) {
            throw new IllegalStateException("Email provider rejected message", ex);
        }
    }
}
