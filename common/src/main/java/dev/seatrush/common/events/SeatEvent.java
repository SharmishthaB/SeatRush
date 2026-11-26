package dev.seatrush.common.events;

/**
 * Every message the services exchange about a seat. Sealed, so the compiler knows the
 * full list and flags any switch that forgets to handle one of them.
 * Field meaning: eventId = the concert/show, seatId = the seat, orderRef = one purchase attempt,
 * userId = the buyer, at = when it happened.
 */
public sealed interface SeatEvent
        permits SeatHeld, SeatReleased, PaymentSucceeded, PaymentFailed, BookingConfirmed {
}
