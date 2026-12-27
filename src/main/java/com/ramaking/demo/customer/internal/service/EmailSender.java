package com.ramaking.demo.customer.internal.service;

public interface EmailSender {
    void send(String recipient, String subject, String body);

    default void send(String recipient, String subject, String body, String messageKey) {
        send(recipient, subject, body);
    }
}
