package com.ramaking.demo.common.security;

import com.ramaking.demo.common.exception.ProblemDetailFactory;
import com.ramaking.demo.common.exception.ProblemDetailWriter;
import io.jsonwebtoken.JwtException;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpStatus;
import org.springframework.lang.NonNull;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.List;
import java.util.UUID;

public class JwtAuthenticationFilter extends OncePerRequestFilter {

    static final String AUTHORIZATION = "Authorization";
    private static final String BEARER_PREFIX = "Bearer ";

    private final JwtTokenProvider jwtTokenProvider;
    private final ProblemDetailWriter problemDetailWriter;

    public JwtAuthenticationFilter(JwtTokenProvider jwtTokenProvider, ProblemDetailWriter problemDetailWriter) {
        this.jwtTokenProvider = jwtTokenProvider;
        this.problemDetailWriter = problemDetailWriter;
    }

    @Override
    protected void doFilterInternal(@NonNull HttpServletRequest request,
                                    @NonNull HttpServletResponse response,
                                    @NonNull FilterChain filterChain) throws ServletException, IOException {
        String header = request.getHeader(AUTHORIZATION);
        if (header == null || header.isBlank()) {
            filterChain.doFilter(request, response);
            return;
        }
        if (header.length() < BEARER_PREFIX.length() || !header.regionMatches(true, 0, BEARER_PREFIX, 0, BEARER_PREFIX.length())) {
            problemDetailWriter.write(response, ProblemDetailFactory.create(
                    HttpStatus.UNAUTHORIZED,
                    "Authorization header must use the Bearer scheme",
                    "UNAUTHORIZED",
                    request));
            return;
        }

        String token = header.substring(BEARER_PREFIX.length()).trim();
        if (token.isEmpty()) {
            problemDetailWriter.write(response, ProblemDetailFactory.unauthorized(request, "Invalid or expired JWT"));
            return;
        }

        try {
            UUID customerId = jwtTokenProvider.parseCustomerId(token);
            UsernamePasswordAuthenticationToken authentication = new UsernamePasswordAuthenticationToken(
                    customerId,
                    null,
                    List.of(new SimpleGrantedAuthority("ROLE_CUSTOMER")));
            SecurityContextHolder.getContext().setAuthentication(authentication);
            filterChain.doFilter(request, response);
        } catch (JwtException | IllegalArgumentException ex) {
            SecurityContextHolder.clearContext();
            problemDetailWriter.write(response, ProblemDetailFactory.unauthorized(request, "Invalid or expired JWT"));
        }
    }
}
