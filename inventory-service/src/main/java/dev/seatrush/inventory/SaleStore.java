package dev.seatrush.inventory;

import java.time.Instant;

import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import dev.seatrush.common.events.ConfirmSeat;
import dev.seatrush.common.events.SeatRejected;
import dev.seatrush.common.events.SeatSold;
import dev.seatrush.common.outbox.Outbox;

/** Saves the outcome of a sale and its reply to booking-service in one transaction. */
@Repository
class SaleStore {

    private final SeatRepository seats;
    private final Outbox outbox;

    SaleStore(SeatRepository seats, Outbox outbox) {
        this.seats = seats;
        this.outbox = outbox;
    }

    /** The final guard: the update changes a row only if nobody has bought the seat yet. */
    @Transactional
    public void sell(ConfirmSeat command) {
        if (seats.sell(command.seatId(), command.eventId(), command.orderRef()) == 1) {
            outbox.add(new SeatSold(command.eventId(), command.seatId(), command.orderRef(), command.userId(), Instant.now()));
            return;
        }
        // A duplicate of this command may have sold the seat a moment ago; rejecting then would undo a good sale.
        boolean soldToThisOrder = seats.findSoldOrderRef(command.seatId()).filter(command.orderRef()::equals).isPresent();
        if (!soldToThisOrder) reject(command);
    }

    @Transactional
    public void reject(ConfirmSeat command) {
        outbox.add(new SeatRejected(command.eventId(), command.seatId(), command.orderRef(), command.userId(), Instant.now()));
    }
}
