package dev.seatrush.common.events;

import java.time.Instant;

/** The payment for an order failed; reason says why. */
public record PaymentFailed(String eventId, String seatId, String orderRef, String userId, Instant at, String reason)
        implements SeatEvent {}
