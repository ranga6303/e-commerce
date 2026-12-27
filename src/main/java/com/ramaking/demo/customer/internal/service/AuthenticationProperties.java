package com.ramaking.demo.customer.internal.service;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

@ConfigurationProperties(prefix = "app.authentication")
public class AuthenticationProperties {
    private Duration refreshTokenLifetime = Duration.ofDays(7);
    private Duration verificationTokenLifetime = Duration.ofHours(24);
    private Duration passwordResetTokenLifetime = Duration.ofMinutes(15);
    private String refreshCookieName = "refresh_token";
    private boolean secureCookie = true;
    private String sameSite = "Strict";
    private List<String> trustedOrigins = new ArrayList<>();

    public Duration getRefreshTokenLifetime() { return refreshTokenLifetime; }
    public void setRefreshTokenLifetime(Duration value) { refreshTokenLifetime = value; }
    public Duration getVerificationTokenLifetime() { return verificationTokenLifetime; }
    public void setVerificationTokenLifetime(Duration value) { verificationTokenLifetime = value; }
    public Duration getPasswordResetTokenLifetime() { return passwordResetTokenLifetime; }
    public void setPasswordResetTokenLifetime(Duration value) { passwordResetTokenLifetime = value; }
    public String getRefreshCookieName() { return refreshCookieName; }
    public void setRefreshCookieName(String value) { refreshCookieName = value; }
    public boolean isSecureCookie() { return secureCookie; }
    public void setSecureCookie(boolean value) { secureCookie = value; }
    public String getSameSite() { return sameSite; }
    public void setSameSite(String value) { sameSite = value; }
    public List<String> getTrustedOrigins() { return trustedOrigins; }
    public void setTrustedOrigins(List<String> value) { trustedOrigins = value == null ? new ArrayList<>() : value; }
}
