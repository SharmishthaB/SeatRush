package dev.seatrush.common.events;

import java.time.Instant;

/** Command: the payment was declined, so free the held seat now instead of waiting for it to expire. */
public record ReleaseSeat(String eventId, String seatId, String orderRef, String userId, Instant at)
        implements SeatEvent {}
