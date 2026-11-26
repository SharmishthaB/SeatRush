package dev.seatrush.common.events;

import java.time.Instant;

/** A hold was cancelled (payment failed or timed out); the seat is free again. */
public record SeatReleased(String eventId, String seatId, String orderRef, String userId, Instant at)
        implements SeatEvent {}
