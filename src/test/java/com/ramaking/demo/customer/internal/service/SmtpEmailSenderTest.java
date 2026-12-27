package com.ramaking.demo.customer.internal.service;

import jakarta.mail.MessagingException;
import jakarta.mail.internet.InternetAddress;
import org.eclipse.angus.mail.smtp.SMTPAddressFailedException;
import org.eclipse.angus.mail.smtp.SMTPSendFailedException;
import org.eclipse.angus.mail.smtp.SMTPSenderFailedException;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.autoconfigure.mail.MailSenderAutoConfiguration;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.mail.MailAuthenticationException;
import org.springframework.mail.MailSendException;
import org.springframework.mail.javamail.JavaMailSenderImpl;

import javax.net.ssl.SSLHandshakeException;
import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.util.Map;
import java.util.UUID;

import static com.ramaking.demo.customer.internal.service.SmtpFailure.Kind.*;
import static org.assertj.core.api.Assertions.assertThat;

class SmtpEmailSenderTest {
    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties(EmailProperties.class)
    @Import({SmtpEmailSender.class, LoggingEmailSender.class})
    @ImportAutoConfiguration(MailSenderAutoConfiguration.class)
    static class Settings {}

    private final ApplicationContextRunner context = new ApplicationContextRunner()
            .withUserConfiguration(Settings.class)
            .withPropertyValues("app.email.host=smtp.resend.com", "app.email.port=587",
                    "app.email.username=resend", "app.email.smtp-auth=true", "app.email.starttls=true");

    @Test
    void authenticatedSubmissionRequiresTlsAndBoundsNetworkOperations() {
        context.withPropertyValues("app.email.provider=smtp", "app.email.password=" + UUID.randomUUID())
                .run(ctx -> {
                    assertThat(ctx).hasSingleBean(SmtpEmailSender.class);
                    var mail = ctx.getBean(JavaMailSenderImpl.class);
                    assertThat(mail.getHost()).isEqualTo("smtp.resend.com");
                    assertThat(mail.getPort()).isEqualTo(587);
                    assertThat(mail.getUsername()).isEqualTo("resend");
                    assertThat(mail.getPassword() != null && !mail.getPassword().isEmpty()).isTrue();
                    var props = mail.getJavaMailProperties();
                    for (String key : new String[]{"auth", "starttls.enable", "starttls.required", "ssl.checkserveridentity"}) {
                        assertThat(props.getProperty("mail.smtp." + key)).isEqualTo("true");
                    }
                    assertThat(props.getProperty("mail.smtp.connectiontimeout")).isEqualTo("5000");
                    assertThat(props.getProperty("mail.smtp.timeout")).isEqualTo("10000");
                    assertThat(props.getProperty("mail.smtp.writetimeout")).isEqualTo("10000");
                });
    }

    @Test
    void missingCredentialsFailOnlyForAuthenticatedSmtp() {
        context.withPropertyValues("app.email.provider=smtp", "app.email.password=")
                .run(ctx -> assertThat(ctx.getStartupFailure()).hasRootCauseMessage(
                        "Authenticated SMTP requires a password"));
        context.withPropertyValues("app.email.provider=logging", "app.email.password=")
                .run(ctx -> assertThat(ctx).hasSingleBean(LoggingEmailSender.class).doesNotHaveBean(JavaMailSenderImpl.class));
    }

    @Test
    void classifiesNestedTransportErrorsWithoutExposingProviderDetails() throws Exception {
        String unsafe = "private@example.test sensitive provider text";
        var address = new InternetAddress("private@example.test");
        Map<Exception, SmtpFailure.Kind> cases = Map.of(
                new MailAuthenticationException(unsafe), AUTHENTICATION_FAILURE,
                new MessagingException(unsafe, new SSLHandshakeException(unsafe)), TLS_FAILURE,
                new MessagingException(unsafe, new ConnectException(unsafe)), CONNECTION_FAILURE,
                new SocketTimeoutException(unsafe), TIMEOUT,
                new SMTPSenderFailedException(address, "MAIL", 550, unsafe), SENDER_REJECTION,
                new SMTPAddressFailedException(address, "RCPT", 550, unsafe), RECIPIENT_REJECTION,
                new SMTPSendFailedException("DATA", 451, unsafe, null, null, null, null), TEMPORARY_PROVIDER_FAILURE,
                new MessagingException(unsafe), OTHER_PROVIDER_FAILURE);
        cases.forEach((error, kind) -> {
            var failure = new SmtpFailure(new MailSendException(Map.of("mime", error)));
            assertThat(failure.kind).isEqualTo(kind);
            assertThat(failure).hasMessage(kind.name()).hasNoCause();
        });
    }
}
