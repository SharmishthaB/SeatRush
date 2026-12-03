package dev.seatrush.baseline;

import java.util.Map;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/baseline/events/{eventId}")
class PurchaseController {

    private final PurchaseService purchaseService;
    private final SeatRepository seats;
    private final PurchaseRepository purchases;

    PurchaseController(PurchaseService purchaseService, SeatRepository seats, PurchaseRepository purchases) {
        this.purchaseService = purchaseService;
        this.seats = seats;
        this.purchases = purchases;
    }

    /** Both headers are required; a missing one makes Spring throw MissingRequestHeaderException (400). */
    @PostMapping("/seats/{seatId}/purchase")
    ResponseEntity<Map<String, String>> purchase(@PathVariable String eventId,
                                                 @PathVariable String seatId,
                                                 @RequestHeader("X-User-Id") String userId,
                                                 @RequestHeader("Idempotency-Key") String idempotencyKey) {
        return switch (purchaseService.purchase(eventId, seatId, userId, idempotencyKey)) {
            case PurchaseResult.Sold sold -> ResponseEntity.ok(Map.of("seatId", sold.seatId(), "status", "SOLD"));
            case PurchaseResult.Taken taken -> ResponseEntity.status(409).body(Map.of("error", "SEAT_TAKEN"));
            case PurchaseResult.LimitExceeded limit -> ResponseEntity.status(409).body(Map.of("error", "LIMIT_EXCEEDED"));
        };
    }

    @GetMapping("/stats")
    Map<String, Long> stats(@PathVariable String eventId) {
        return Map.of(
                "sold", seats.countByEventIdAndStatus(eventId, Seat.Status.SOLD),
                "available", seats.countByEventIdAndStatus(eventId, Seat.Status.AVAILABLE),
                "oversold", purchases.countOversoldSeats(eventId));
    }
}
