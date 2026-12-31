package dev.seatrush.waitingroom;

import java.time.Instant;

/** A buyer's place in the queue. Position 1 is next in line, 0 means let in. */
record Place(long position, Instant ticketExpiresAt) {

    boolean admitted() {
        return position == 0;
    }
}
