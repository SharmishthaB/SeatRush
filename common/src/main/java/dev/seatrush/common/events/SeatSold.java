package dev.seatrush.common.events;

import java.time.Instant;

/** Event: the seat now permanently belongs to this order. */
public record SeatSold(String eventId, String seatId, String orderRef, String userId, Instant at)
        implements SeatEvent {}
