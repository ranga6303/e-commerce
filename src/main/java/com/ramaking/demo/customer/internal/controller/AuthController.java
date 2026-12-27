package com.ramaking.demo.customer.internal.controller;

import com.ramaking.demo.customer.internal.service.AuthResponse;
import com.ramaking.demo.customer.internal.service.CustomerAuthService;
import com.ramaking.demo.customer.internal.service.AuthLifecycleService;
import com.ramaking.demo.customer.internal.service.AuthSessionService;
import com.ramaking.demo.customer.internal.service.AuthenticationProperties;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.CookieValue;
import org.springframework.security.core.Authentication;
import com.ramaking.demo.common.exception.UnauthorizedException;
import com.ramaking.demo.common.exception.ConflictException;
import org.springframework.dao.DataIntegrityViolationException;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.ResponseCookie;
import jakarta.servlet.http.HttpServletResponse;
import java.time.Duration;

@RestController
@RequestMapping("/api/v1/auth")
public class AuthController {

    private final CustomerAuthService customerAuthService;
    private final AuthLifecycleService lifecycle;
    private final AuthSessionService sessions;
    private final AuthenticationProperties authenticationProperties;

    public AuthController(CustomerAuthService customerAuthService, AuthLifecycleService lifecycle,
                          AuthSessionService sessions, AuthenticationProperties authenticationProperties) {
        this.customerAuthService = customerAuthService;
        this.lifecycle = lifecycle;
        this.sessions = sessions;
        this.authenticationProperties = authenticationProperties;
    }

    @PostMapping("/register")
    ResponseEntity<RegistrationResponse> register(@Valid @RequestBody RegistrationRequest request) {
        try {
            AuthResponse result = customerAuthService.register(
                    request.name(), request.email(), request.password(), request.defaultAddress());
            return ResponseEntity.status(HttpStatus.CREATED).body(new RegistrationResponse(result.customerId(), true));
        } catch (ConflictException | DataIntegrityViolationException ex) {
            // Registration must not disclose whether an email is already present.
            return ResponseEntity.status(HttpStatus.CREATED).body(new RegistrationResponse(null, true));
        }
    }

    @PostMapping("/login")
    AuthResponse login(@Valid @RequestBody LoginRequest request, HttpServletResponse response) {
        AuthResponse result = customerAuthService.login(request.email(), request.password());
        setRefreshCookie(response, result.refreshToken());
        return new AuthResponse(result.token(), result.customerId());
    }

    @PostMapping("/verify-email")
    void verify(@Valid @RequestBody TokenRequest request) { lifecycle.verify(request.token()); }

    @PostMapping("/verification/resend")
    void resend(@Valid @RequestBody EmailRequest request) { lifecycle.resend(request.email()); }

    @PostMapping("/refresh")
    AuthResponse refresh(@RequestBody(required = false) RefreshRequest request,
                         @CookieValue(name = "refresh_token", required = false) String cookie,
                         HttpServletResponse response, HttpServletRequest httpRequest) {
        requireTrustedOriginForCookie(httpRequest, cookie);
        String raw = request != null && request.refreshToken() != null ? request.refreshToken() : cookie;
        AuthResponse result = sessions.rotate(raw);
        setRefreshCookie(response, result.refreshToken());
        return new AuthResponse(result.token(), result.customerId());
    }

    @PostMapping("/logout")
    void logout(@CookieValue(name = "refresh_token", required = false) String cookie,
                Authentication authentication, HttpServletResponse response, HttpServletRequest request) {
        requireTrustedOriginForCookie(request, cookie);
        if (authentication != null && authentication.getPrincipal() instanceof java.util.UUID id) {
            sessions.revoke(cookie, id);
        }
        clearRefreshCookie(response);
    }

    @PostMapping("/logout-all")
    void logoutAll(Authentication authentication, HttpServletResponse response) {
        if (authentication != null && authentication.getPrincipal() instanceof java.util.UUID id) sessions.revokeAll(id);
        clearRefreshCookie(response);
    }

    @PostMapping("/forgot-password")
    void forgot(@Valid @RequestBody EmailRequest request) { lifecycle.requestReset(request.email()); }

    @PostMapping("/reset-password")
    void reset(@Valid @RequestBody ResetRequest request) { lifecycle.reset(request.token(), request.password()); }

    private void setRefreshCookie(HttpServletResponse response, String token) {
        response.setHeader("Set-Cookie", ResponseCookie.from(authenticationProperties.getRefreshCookieName(), token)
                .httpOnly(true).secure(authenticationProperties.isSecureCookie())
                .sameSite(authenticationProperties.getSameSite())
                .path("/api/v1/auth").maxAge(authenticationProperties.getRefreshTokenLifetime()).build().toString());
    }

    private void clearRefreshCookie(HttpServletResponse response) {
        response.setHeader("Set-Cookie", ResponseCookie.from(authenticationProperties.getRefreshCookieName(), "")
                .httpOnly(true).secure(authenticationProperties.isSecureCookie()).sameSite(authenticationProperties.getSameSite())
                .path("/api/v1/auth").maxAge(Duration.ZERO).build().toString());
    }

    private void requireTrustedOriginForCookie(HttpServletRequest request, String cookie) {
        String origin = request.getHeader("Origin");
        if (cookie == null || cookie.isBlank() || origin == null || origin.isBlank()) return;
        if (!authenticationProperties.getTrustedOrigins().contains(origin)) {
            throw new UnauthorizedException("Untrusted request origin");
        }
    }

    public record RegistrationRequest(
            @NotBlank @Size(max = 255) String name,
            @NotBlank @Email @Size(max = 255) String email,
            @NotBlank @Size(min = 8, max = 200) String password,
            @Size(max = 2000) String defaultAddress) {
    }

    public record LoginRequest(
            @NotBlank @Email String email,
            @NotBlank String password) {
    }

    public record RegistrationResponse(java.util.UUID customerId, boolean verificationRequired) {}

    public record EmailRequest(@NotBlank @Email @Size(max = 255) String email) {}
    public record TokenRequest(@NotBlank String token) {}
    public record RefreshRequest(String refreshToken) {}
    public record ResetRequest(@NotBlank String token, @NotBlank @Size(min = 8, max = 200) String password) {}
}
