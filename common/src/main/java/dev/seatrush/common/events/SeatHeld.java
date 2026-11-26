package dev.seatrush.common.events;

import java.time.Instant;

/** A buyer claimed a seat; it is reserved for them until the hold expires. */
public record SeatHeld(String eventId, String seatId, String orderRef, String userId, Instant at)
        implements SeatEvent {}
