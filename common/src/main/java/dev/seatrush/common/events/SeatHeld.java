package dev.seatrush.common.events;

import java.time.Instant;

/** Event: a buyer claimed a seat; it is reserved for them until expiresAt. */
public record SeatHeld(String eventId, String seatId, String orderRef, String userId, Instant at, Instant expiresAt)
        implements SeatEvent {}
