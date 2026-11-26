package dev.seatrush.common.events;

import java.time.Instant;

/** The payment for an order went through. */
public record PaymentSucceeded(String eventId, String seatId, String orderRef, String userId, Instant at)
        implements SeatEvent {}
