package com.ramaking.demo.common.web;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.MDC;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.lang.NonNull;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class TraceIdFilter extends OncePerRequestFilter {

    static final String TRACE_HEADER = "X-Trace-Id";

    @Override
    protected void doFilterInternal(@NonNull HttpServletRequest request,
                                    @NonNull HttpServletResponse response,
                                    @NonNull FilterChain filterChain) throws ServletException, IOException {
        String incoming = request.getHeader(TRACE_HEADER);
        boolean added = false;
        if ((MDC.get("traceId") == null || MDC.get("traceId").isBlank())
                && incoming != null
                && !incoming.isBlank()) {
            MDC.put("traceId", incoming.trim());
            added = true;
        }
        try {
            filterChain.doFilter(request, response);
        } finally {
            String traceId = MDC.get("traceId");
            if (traceId != null && !traceId.isBlank() && !response.isCommitted()) {
                response.setHeader(TRACE_HEADER, traceId);
            }
            if (added) {
                MDC.remove("traceId");
            }
        }
    }
}
