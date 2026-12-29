package dev.seatrush.common.events;

import java.time.Instant;

/**
 * Every message the services exchange about a seat. Sealed, so the compiler knows the
 * full list and flags any switch that forgets to handle one of them.
 * Events say what happened; commands ask for something and can be refused.
 * Field meaning: eventId = the concert/show, seatId = the seat, orderRef = one purchase attempt,
 * userId = the buyer, at = when it happened.
 */
public sealed interface SeatEvent
        permits SeatHeld, SeatSold, SeatRejected, ConfirmSeat, ReleaseSeat {

    String eventId();

    Instant at();
}
