package com.ramaking.demo.customer.internal.service;

import jakarta.mail.AuthenticationFailedException;
import jakarta.mail.MessagingException;
import org.eclipse.angus.mail.smtp.SMTPAddressFailedException;
import org.eclipse.angus.mail.smtp.SMTPSendFailedException;
import org.eclipse.angus.mail.smtp.SMTPSenderFailedException;
import org.springframework.mail.MailAuthenticationException;
import org.springframework.mail.MailSendException;

import javax.net.ssl.SSLException;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.util.ArrayDeque;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Locale;
import java.util.concurrent.TimeoutException;

// Do not retain provider exception text, addresses or failed MIME messages.
final class SmtpFailure extends RuntimeException {
    enum Kind {
        AUTHENTICATION_FAILURE, TLS_FAILURE, CONNECTION_FAILURE, TIMEOUT,
        SENDER_REJECTION, RECIPIENT_REJECTION, TEMPORARY_PROVIDER_FAILURE, OTHER_PROVIDER_FAILURE
    }

    final Kind kind;

    SmtpFailure(Exception failure) {
        this(classify(failure));
    }

    private SmtpFailure(Kind kind) {
        super(kind.name());
        this.kind = kind;
    }

    private static Kind classify(Exception failure) {
        var pending = new ArrayDeque<Throwable>();
        var seen = Collections.newSetFromMap(new IdentityHashMap<Throwable, Boolean>());
        pending.add(failure);
        Kind fallback = Kind.OTHER_PROVIDER_FAILURE;
        while (!pending.isEmpty()) {
            Throwable error = pending.remove();
            if (!seen.add(error)) continue;
            if (error instanceof MailSendException send) Collections.addAll(pending, send.getMessageExceptions());
            if (error.getCause() != null) pending.add(error.getCause());
            if (error instanceof SocketTimeoutException || error instanceof TimeoutException) return Kind.TIMEOUT;
            if (error instanceof SSLException) return Kind.TLS_FAILURE;
            if (error instanceof MessagingException && error.getMessage() != null
                    && error.getMessage().toUpperCase(Locale.ROOT).contains("STARTTLS")) return Kind.TLS_FAILURE;
            if (error instanceof AuthenticationFailedException || error instanceof MailAuthenticationException)
                return Kind.AUTHENTICATION_FAILURE;
            if (error instanceof SocketException || error instanceof UnknownHostException)
                fallback = Kind.CONNECTION_FAILURE;
            if (error instanceof SMTPSenderFailedException sender)
                return response(sender.getReturnCode(), Kind.SENDER_REJECTION);
            if (error instanceof SMTPAddressFailedException recipient)
                return response(recipient.getReturnCode(), Kind.RECIPIENT_REJECTION);
            if (error instanceof SMTPSendFailedException send)
                fallback = response(send.getReturnCode(), Kind.OTHER_PROVIDER_FAILURE);
        }
        return fallback;
    }

    private static Kind response(int code, Kind rejection) {
        if (code == 530 || code == 535) return Kind.AUTHENTICATION_FAILURE;
        return code >= 400 && code < 500 ? Kind.TEMPORARY_PROVIDER_FAILURE : rejection;
    }
}
