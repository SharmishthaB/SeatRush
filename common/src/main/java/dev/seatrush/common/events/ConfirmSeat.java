package dev.seatrush.common.events;

import java.time.Instant;

/** Command: the payment is authorized, so sell the seat if this order still holds it. */
public record ConfirmSeat(String eventId, String seatId, String orderRef, String userId, Instant at)
        implements SeatEvent {}
