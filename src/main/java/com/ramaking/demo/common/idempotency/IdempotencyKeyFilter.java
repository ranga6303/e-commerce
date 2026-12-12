package com.ramaking.demo.common.idempotency;

import com.ramaking.demo.common.exception.BadRequestException;
import com.ramaking.demo.common.exception.ProblemDetailFactory;
import com.ramaking.demo.common.exception.ProblemDetailWriter;
import com.ramaking.demo.common.web.RequestPaths;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpStatus;
import org.springframework.lang.NonNull;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

@Component
public class IdempotencyKeyFilter extends OncePerRequestFilter {

    private final ProblemDetailWriter problemDetailWriter;

    public IdempotencyKeyFilter(ProblemDetailWriter problemDetailWriter) {
        this.problemDetailWriter = problemDetailWriter;
    }

    @Override
    protected void doFilterInternal(@NonNull HttpServletRequest request,
                                    @NonNull HttpServletResponse response,
                                    @NonNull FilterChain filterChain) throws ServletException, IOException {
        String path = RequestPaths.pathWithinApplication(request);
        if (!"POST".equalsIgnoreCase(request.getMethod()) || !"/api/v1/checkout".equals(path)) {
            filterChain.doFilter(request, response);
            return;
        }
        try {
            String key = IdempotencyKeys.validate(request.getHeader(IdempotencyKeys.HEADER));
            request.setAttribute(IdempotencyKeys.ATTRIBUTE, key);
            filterChain.doFilter(request, response);
        } catch (BadRequestException ex) {
            problemDetailWriter.write(response, ProblemDetailFactory.create(
                    HttpStatus.BAD_REQUEST, ex.getMessage(), ex.getCode(), request));
        }
    }
}
