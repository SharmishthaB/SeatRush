package dev.seatrush.common.events;

import java.time.Instant;

/** Event: the seat could not be sold, because this order no longer holds it. */
public record SeatRejected(String eventId, String seatId, String orderRef, String userId, Instant at)
        implements SeatEvent {}
