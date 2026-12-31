package dev.seatrush.inventory;

import java.time.Instant;
import java.util.Map;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import dev.seatrush.admission.AdmissionTokens;
import dev.seatrush.admission.RateLimiter;

@RestController
@RequestMapping("/api/inventory/events/{eventId}")
class HoldController {

    private final HoldService holdService;
    private final AdmissionTokens tokens;
    private final RateLimiter rateLimiter;
    private final int limitPerUser;

    HoldController(HoldService holdService, AdmissionTokens tokens, RateLimiter rateLimiter,
                   @Value("${seatrush.rate-limit.per-user}") int limitPerUser) {
        this.holdService = holdService;
        this.tokens = tokens;
        this.rateLimiter = rateLimiter;
        this.limitPerUser = limitPerUser;
    }

    /**
     * A missing user or key header makes Spring throw MissingRequestHeaderException (400).
     * The token is optional here only so that a missing one gives 403, like any other bad token.
     */
    @PostMapping("/seats/{seatId}/hold")
    Map<String, String> hold(@PathVariable String eventId,
                             @PathVariable String seatId,
                             @RequestHeader("X-User-Id") String userId,
                             @RequestHeader("Idempotency-Key") String idempotencyKey,
                             @RequestHeader(name = "X-Admission-Token", required = false) String token) {
        // Limits match the column sizes in V1__init.sql; checked before Redis so bad input never claims a seat.
        requireLength("eventId", eventId, 36);
        requireLength("seatId", seatId, 36);
        requireLength("X-User-Id", userId, 64);
        requireLength("Idempotency-Key", idempotencyKey, 64);
        // Cheapest check first: this one needs neither Redis nor MySQL, so a crowd without tokens can't slow them down.
        if (!tokens.isValid(token, eventId, userId)) throw new AdmissionRequiredException();
        rateLimiter.check("hold", "{" + eventId + "}:" + userId, limitPerUser);
        Hold hold = holdService.hold(eventId, seatId, userId, idempotencyKey);
        return Map.of("orderRef", hold.getOrderRef(), "seatId", hold.getSeatId(),
                "status", hold.status(Instant.now()), "expiresAt", hold.getExpiresAt().toString());
    }

    /** IllegalArgumentException is mapped to 400 by ApiErrors. */
    private static void requireLength(String name, String value, int max) {
        if (value.isBlank() || value.length() > max) {
            throw new IllegalArgumentException(name + " must be 1 to " + max + " characters");
        }
    }
}
