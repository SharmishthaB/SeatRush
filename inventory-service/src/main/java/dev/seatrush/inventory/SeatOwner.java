package dev.seatrush.inventory;

import java.time.Instant;

/** Who has a seat according to MySQL. expiresAt is null once the seat is sold. Public so JPA queries can create it. */
public record SeatOwner(String eventId, String seatId, String orderRef, String userId, Instant expiresAt) {
}
