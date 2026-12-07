package dev.seatrush.inventory;

import java.time.Instant;
import java.util.Map;

import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/inventory/events/{eventId}")
class HoldController {

    private final HoldService holdService;

    HoldController(HoldService holdService) {
        this.holdService = holdService;
    }

    /** Both headers are required; a missing one makes Spring throw MissingRequestHeaderException (400). */
    @PostMapping("/seats/{seatId}/hold")
    Map<String, String> hold(@PathVariable String eventId,
                             @PathVariable String seatId,
                             @RequestHeader("X-User-Id") String userId,
                             @RequestHeader("Idempotency-Key") String idempotencyKey) {
        // Limits match the column sizes in V1__init.sql; checked before Redis so bad input never claims a seat.
        requireLength("eventId", eventId, 36);
        requireLength("seatId", seatId, 36);
        requireLength("X-User-Id", userId, 64);
        requireLength("Idempotency-Key", idempotencyKey, 64);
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
