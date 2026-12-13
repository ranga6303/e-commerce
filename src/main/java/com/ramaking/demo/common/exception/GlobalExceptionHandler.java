package com.ramaking.demo.common.exception;

import jakarta.persistence.EntityNotFoundException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.ConstraintViolationException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;

@RestControllerAdvice
public class GlobalExceptionHandler {

    @ExceptionHandler(MethodArgumentNotValidException.class)
    ResponseEntity<ProblemDetail> handleValidation(MethodArgumentNotValidException ex, HttpServletRequest request) {
        List<Map<String, String>> errors = ex.getBindingResult().getFieldErrors().stream()
                .map(error -> Map.of(
                        "field", error.getField(),
                        "message", error.getDefaultMessage() == null ? "Invalid value" : error.getDefaultMessage()))
                .toList();
        ProblemDetail problem = ProblemDetailFactory.create(
                HttpStatus.BAD_REQUEST, "Request validation failed", "VALIDATION_ERROR", request);
        problem.setProperty("errors", errors);
        return respond(problem);
    }

    @ExceptionHandler({HandlerMethodValidationException.class, ConstraintViolationException.class})
    ResponseEntity<ProblemDetail> handleConstraint(Exception ex, HttpServletRequest request) {
        return respond(ProblemDetailFactory.create(
                HttpStatus.BAD_REQUEST, "Request validation failed", "VALIDATION_ERROR", request));
    }

    @ExceptionHandler({
            HttpMessageNotReadableException.class,
            MethodArgumentTypeMismatchException.class,
            MissingRequestHeaderException.class,
            HttpMediaTypeNotSupportedException.class,
            HttpRequestMethodNotSupportedException.class
    })
    ResponseEntity<ProblemDetail> handleMalformed(Exception ex, HttpServletRequest request) {
        String detail;
        String code;
        HttpStatus status;
        if (ex instanceof MissingRequestHeaderException missing) {
            detail = missing.getHeaderName() + " header is required";
            code = "MISSING_HEADER";
            status = HttpStatus.BAD_REQUEST;
        } else if (ex instanceof HttpMediaTypeNotSupportedException) {
            detail = "Content type is not supported";
            code = "UNSUPPORTED_MEDIA_TYPE";
            status = HttpStatus.UNSUPPORTED_MEDIA_TYPE;
        } else if (ex instanceof HttpRequestMethodNotSupportedException) {
            detail = "HTTP method is not supported for this resource";
            code = "METHOD_NOT_ALLOWED";
            status = HttpStatus.METHOD_NOT_ALLOWED;
        } else {
            detail = "Request is malformed";
            code = "BAD_REQUEST";
            status = HttpStatus.BAD_REQUEST;
        }
        return respond(ProblemDetailFactory.create(status, detail, code, request));
    }

    @ExceptionHandler(BadRequestException.class)
    ResponseEntity<ProblemDetail> handleBadRequest(BadRequestException ex, HttpServletRequest request) {
        return respond(ProblemDetailFactory.create(HttpStatus.BAD_REQUEST, ex.getMessage(), ex.getCode(), request));
    }

    @ExceptionHandler({UnauthorizedException.class, AuthenticationException.class})
    ResponseEntity<ProblemDetail> handleUnauthorized(Exception ex, HttpServletRequest request) {
        String detail = ex.getMessage() == null || ex.getMessage().isBlank()
                ? "Authentication is required"
                : ex.getMessage();
        return respond(ProblemDetailFactory.unauthorized(request, detail));
    }

    @ExceptionHandler(AccessDeniedException.class)
    ResponseEntity<ProblemDetail> handleForbidden(AccessDeniedException ex, HttpServletRequest request) {
        return respond(ProblemDetailFactory.create(HttpStatus.FORBIDDEN, "Access is denied", "FORBIDDEN", request));
    }

    @ExceptionHandler({ResourceNotFoundException.class, EntityNotFoundException.class, NoSuchElementException.class})
    ResponseEntity<ProblemDetail> handleNotFound(Exception ex, HttpServletRequest request) {
        String detail = ex.getMessage() == null || ex.getMessage().isBlank() ? "Resource not found" : ex.getMessage();
        return respond(ProblemDetailFactory.create(HttpStatus.NOT_FOUND, detail, "NOT_FOUND", request));
    }

    @ExceptionHandler(ConflictException.class)
    ResponseEntity<ProblemDetail> handleConflict(ConflictException ex, HttpServletRequest request) {
        return respond(ProblemDetailFactory.create(HttpStatus.CONFLICT, ex.getMessage(), ex.getCode(), request));
    }

    @ExceptionHandler(ObjectOptimisticLockingFailureException.class)
    ResponseEntity<ProblemDetail> handleOptimisticLock(ObjectOptimisticLockingFailureException ex, HttpServletRequest request) {
        return respond(ProblemDetailFactory.create(
                HttpStatus.CONFLICT, "The resource was updated concurrently", "OPTIMISTIC_LOCK", request));
    }

    @ExceptionHandler(DataIntegrityViolationException.class)
    ResponseEntity<ProblemDetail> handleIntegrity(DataIntegrityViolationException ex, HttpServletRequest request) {
        return respond(ProblemDetailFactory.create(
                HttpStatus.CONFLICT, "The request conflicts with the current state of the resource", "CONFLICT", request));
    }

    @ExceptionHandler(RateLimitExceededException.class)
    ResponseEntity<ProblemDetail> handleRateLimit(RateLimitExceededException ex, HttpServletRequest request) {
        ProblemDetail problem = ProblemDetailFactory.create(
                HttpStatus.TOO_MANY_REQUESTS, ex.getMessage(), "RATE_LIMIT_EXCEEDED", request);
        return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
                .header(HttpHeaders.RETRY_AFTER, "60")
                .contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .body(problem);
    }

    @ExceptionHandler(UpstreamException.class)
    ResponseEntity<ProblemDetail> handleUpstream(UpstreamException ex, HttpServletRequest request) {
        String detail = ex.getMessage() == null || ex.getMessage().isBlank()
                ? "Payment provider request failed"
                : ex.getMessage();
        return respond(ProblemDetailFactory.create(HttpStatus.BAD_GATEWAY, detail, "BAD_GATEWAY", request));
    }

    @ExceptionHandler(ResponseStatusException.class)
    ResponseEntity<ProblemDetail> handleResponseStatus(ResponseStatusException ex, HttpServletRequest request) {
        HttpStatus status = HttpStatus.resolve(ex.getStatusCode().value());
        if (status == null) {
            status = HttpStatus.INTERNAL_SERVER_ERROR;
        }
        String detail = ex.getReason() == null ? status.getReasonPhrase() : ex.getReason();
        return respond(ProblemDetailFactory.create(status, detail, status.name(), request));
    }

    private static ResponseEntity<ProblemDetail> respond(ProblemDetail problem) {
        return ResponseEntity.status(problem.getStatus())
                .contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .body(problem);
    }
}
