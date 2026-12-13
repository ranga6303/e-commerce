package com.ramaking.demo.common.security;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.security.authorization.AuthorizationDecision;
import org.springframework.security.authorization.AuthorizationManager;
import org.springframework.security.web.access.intercept.RequestAuthorizationContext;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.function.Supplier;

final class OperationalEndpointAuthorizationManager implements AuthorizationManager<RequestAuthorizationContext> {

    private static final String HEADER = "X-Operational-Token";
    private final OperationalEndpointProperties properties;

    OperationalEndpointAuthorizationManager(OperationalEndpointProperties properties) {
        this.properties = properties;
    }

    @Override
    public AuthorizationDecision check(Supplier<org.springframework.security.core.Authentication> authentication,
                                       RequestAuthorizationContext context) {
        HttpServletRequest request = context.getRequest();
        String configured = properties.getToken();
        String supplied = request.getHeader(HEADER);
        if ((supplied == null || supplied.isBlank()) && request.getHeader("Authorization") != null) {
            String authorization = request.getHeader("Authorization");
            if (authorization.regionMatches(true, 0, "Bearer ", 0, 7)) {
                supplied = authorization.substring(7);
            }
        }
        boolean authorized = configured != null && !configured.isBlank()
                && supplied != null
                && MessageDigest.isEqual(configured.getBytes(StandardCharsets.UTF_8),
                supplied.getBytes(StandardCharsets.UTF_8));
        return new AuthorizationDecision(authorized);
    }
}
