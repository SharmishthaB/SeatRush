package dev.seatrush.inventory;

import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import dev.seatrush.admission.RateLimitedException;

/** Maps exceptions to HTTP status codes in one place. */
@RestControllerAdvice
class ApiErrors {

    private static final Logger log = LoggerFactory.getLogger(ApiErrors.class);

    @ExceptionHandler(SeatNotFoundException.class)
    ResponseEntity<Map<String, String>> notFound(SeatNotFoundException e) {
        return ResponseEntity.status(404).body(Map.of("error", "NOT_FOUND"));
    }

    @ExceptionHandler(HoldConflictException.class)
    ResponseEntity<Map<String, String>> conflict(HoldConflictException e) {
        return ResponseEntity.status(409).body(Map.of("error", e.error()));
    }

    @ExceptionHandler(IdempotencyKeyReusedException.class)
    ResponseEntity<Map<String, String>> keyReused(IdempotencyKeyReusedException e) {
        return ResponseEntity.status(422).body(Map.of("error", "IDEMPOTENCY_KEY_REUSED"));
    }

    @ExceptionHandler({MissingRequestHeaderException.class, IllegalArgumentException.class})
    ResponseEntity<Map<String, String>> badRequest(Exception e) {
        return ResponseEntity.badRequest().body(Map.of("error", "BAD_REQUEST", "message", e.getMessage()));
    }

    @ExceptionHandler(AdmissionRequiredException.class)
    ResponseEntity<Map<String, String>> admissionRequired(AdmissionRequiredException e) {
        return ResponseEntity.status(403).body(Map.of("error", "ADMISSION_REQUIRED"));
    }

    @ExceptionHandler(RateLimitedException.class)
    ResponseEntity<Map<String, String>> rateLimited(RateLimitedException e) {
        return ResponseEntity.status(429).body(Map.of("error", "RATE_LIMITED"));
    }

    /** No DB connection free within Hikari's connection-timeout, or Redis down or too slow: tell the client to back off instead of hanging. */
    @ExceptionHandler({CannotCreateTransactionException.class, DataAccessResourceFailureException.class, QueryTimeoutException.class})
    ResponseEntity<Map<String, String>> unavailable(Exception e) {
        log.warn("MySQL or Redis unavailable: {}", e.getMessage());
        return ResponseEntity.status(503).body(Map.of("error", "UNAVAILABLE"));
    }
}
