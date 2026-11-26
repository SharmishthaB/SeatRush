package dev.seatrush.common.events;

import java.time.Instant;

/** The seat is permanently sold to the buyer. */
public record BookingConfirmed(String eventId, String seatId, String orderRef, String userId, Instant at)
        implements SeatEvent {}
