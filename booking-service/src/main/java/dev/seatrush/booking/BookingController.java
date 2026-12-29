package dev.seatrush.booking;

import java.util.Map;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

/** Buyers poll this after holding a seat. An order appears about a second after the hold, once SeatHeld arrives. */
@RestController
class BookingController {

    private final OrderRepository orders;

    BookingController(OrderRepository orders) {
        this.orders = orders;
    }

    @GetMapping("/api/bookings/{orderRef}")
    ResponseEntity<Map<String, String>> get(@PathVariable String orderRef, @RequestHeader("X-User-Id") String userId) {
        return orders.findById(orderRef)
                .filter(order -> order.getUserId().equals(userId))
                .map(order -> ResponseEntity.ok(Map.of(
                        "orderRef", order.getOrderRef(), "eventId", order.getEventId(),
                        "seatId", order.getSeatId(), "status", order.getStatus().name())))
                .orElseGet(() -> ResponseEntity.status(404).body(Map.of("error", "NOT_FOUND")));
    }
}
