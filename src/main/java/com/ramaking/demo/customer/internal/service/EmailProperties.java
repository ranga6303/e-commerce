package com.ramaking.demo.customer.internal.service;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "app.email")
public class EmailProperties {
    private String provider = "logging";
    private boolean smtpAuth;
    private boolean starttls;
    private String host = "localhost";
    private int port = 1025;
    private String username = "";
    private String password = "";
    private String fromAddress = "no-reply@localhost.test";
    private String fromName = "Minimal E-Commerce";
    private String publicBaseUrl = "http://localhost:8080";
    private String verificationPath = "/verify-email";
    private String passwordResetPath = "/reset-password";
    private String encryptionKey;

    public String getProvider() { return provider; }
    public boolean isSmtpAuth() { return smtpAuth; }
    public void setSmtpAuth(boolean smtpAuth) { this.smtpAuth = smtpAuth; }
    public boolean isStarttls() { return starttls; }
    public void setStarttls(boolean starttls) { this.starttls = starttls; }
    public void setProvider(String value) { provider = value; }
    public String getHost() { return host; }
    public void setHost(String value) { host = value; }
    public int getPort() { return port; }
    public void setPort(int value) { port = value; }
    public String getUsername() { return username; }
    public void setUsername(String value) { username = value; }
    public String getPassword() { return password; }
    public void setPassword(String value) { password = value; }

    public String getFromAddress() { return fromAddress; }
    public void setFromAddress(String value) { fromAddress = value; }
    public String getFromName() { return fromName; }
    public void setFromName(String value) { fromName = value; }
    public String getPublicBaseUrl() { return publicBaseUrl; }
    public void setPublicBaseUrl(String value) { publicBaseUrl = value; }
    public String getVerificationPath() { return verificationPath; }
    public void setVerificationPath(String value) { verificationPath = value; }
    public String getPasswordResetPath() { return passwordResetPath; }
    public void setPasswordResetPath(String value) { passwordResetPath = value; }
    public String getEncryptionKey() { return encryptionKey; }
    public void setEncryptionKey(String value) { encryptionKey = value; }
}
