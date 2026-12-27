package com.ramaking.demo.customer.internal.service;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.PropertySource;
import org.springframework.util.Assert;
import org.springframework.util.StringUtils;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.MimeMessageHelper;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name = "app.email.provider", havingValue = "smtp")
@PropertySource("classpath:smtp.properties")
public class SmtpEmailSender implements EmailSender {
    private final JavaMailSender mail;
    private final EmailProperties properties;

    public SmtpEmailSender(JavaMailSender mail, EmailProperties properties) {
        Assert.hasText(properties.getHost(), "SMTP host is required");
        Assert.hasText(properties.getFromAddress(), "SMTP sender address is required");
        Assert.isTrue(properties.getPort() > 0 && properties.getPort() <= 65535, "Invalid SMTP port");
        if (properties.isSmtpAuth()) {
            Assert.hasText(properties.getUsername(), "Authenticated SMTP requires a username");
            Assert.hasText(properties.getPassword(), "Authenticated SMTP requires a password");
            Assert.isTrue(properties.isStarttls(), "Authenticated SMTP requires STARTTLS");
        } else {
            Assert.isTrue(!StringUtils.hasText(properties.getUsername()) && !StringUtils.hasText(properties.getPassword()),
                    "Enable SMTP authentication when supplying credentials");
        }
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
            helper.setFrom(properties.getFromAddress(), properties.getFromName());
            helper.setTo(recipient);
            helper.setSubject(subject);
            helper.setText(body, false);
            if (messageKey != null) message.setHeader("X-Message-Key", messageKey);
            mail.send(message);
        } catch (org.springframework.mail.MailException | jakarta.mail.MessagingException
                 | java.io.UnsupportedEncodingException ex) {
            throw new SmtpFailure(ex);
        }
    }
}
