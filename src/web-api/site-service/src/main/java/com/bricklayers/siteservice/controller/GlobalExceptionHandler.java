package com.bricklayers.siteservice.controller;

import com.bricklayers.siteservice.client.UserDirectoryCircuitOpenException;
import com.bricklayers.siteservice.client.UserDirectoryUnavailableException;
import com.bricklayers.siteservice.client.UserNotFoundException;
import com.bricklayers.siteservice.service.ForemanRejectedException;
import com.bricklayers.siteservice.service.InvalidStatusTransitionException;
import com.bricklayers.siteservice.service.SiteNotFoundException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import java.time.Instant;

@Slf4j
@RestControllerAdvice
public class GlobalExceptionHandler {
    public record ErrorResponse(Instant timestamp, int status, String error, String message) {
    }

    @ExceptionHandler(SiteNotFoundException.class)
    ResponseEntity<ErrorResponse> siteNotFound(SiteNotFoundException e) {
        return body(HttpStatus.NOT_FOUND, e.getMessage());
    }

    @ExceptionHandler(UserNotFoundException.class)
    ResponseEntity<ErrorResponse> userNotFound(UserNotFoundException e) {
        return body(HttpStatus.UNPROCESSABLE_CONTENT, e.getMessage());
    }

    @ExceptionHandler(ForemanRejectedException.class)
    ResponseEntity<ErrorResponse> foremanRejected(ForemanRejectedException e) {
        return body(HttpStatus.UNPROCESSABLE_CONTENT, e.getMessage());
    }

    @ExceptionHandler(InvalidStatusTransitionException.class)
    ResponseEntity<ErrorResponse> invalidTransition(InvalidStatusTransitionException e) {
        return body(HttpStatus.CONFLICT, e.getMessage());
    }

    @ExceptionHandler(UserDirectoryUnavailableException.class)
    ResponseEntity<ErrorResponse> userServiceDown(UserDirectoryUnavailableException e) {
        log.warn("{}", e.getMessage());
        return body(HttpStatus.SERVICE_UNAVAILABLE, "user-service is not available, try again later");
    }

    /** Lab 10: the breaker rejected the call without contacting user-service. */
    @ExceptionHandler(UserDirectoryCircuitOpenException.class)
    ResponseEntity<ErrorResponse> userServiceCircuitOpen(UserDirectoryCircuitOpenException e) {
        log.info("Request rejected by the open circuit breaker");
        return body(HttpStatus.SERVICE_UNAVAILABLE, "Circuit breaker is OPEN: " + e.getMessage());
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    ResponseEntity<ErrorResponse> invalid(MethodArgumentNotValidException e) {
        String message = e.getBindingResult().getFieldErrors().stream()
                .map(error -> error.getField() + " " + error.getDefaultMessage())
                .reduce((a, b) -> a + "; " + b).orElse("Validation failed");
        return body(HttpStatus.BAD_REQUEST, message);
    }

    private static ResponseEntity<ErrorResponse> body(HttpStatus status, String message) {
        return ResponseEntity.status(status)
                .body(new ErrorResponse(Instant.now(), status.value(), status.getReasonPhrase(), message));
    }
}
