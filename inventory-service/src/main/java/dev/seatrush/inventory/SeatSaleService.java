package dev.seatrush.inventory;

import org.springframework.stereotype.Service;

import dev.seatrush.common.events.ConfirmSeat;

/**
 * Sells a held seat: Redis first, then MySQL. Every step can be repeated safely, because Kafka may deliver a command
 * twice. If we stop between the two, the seat stays blocked in Redis and the redelivered command finishes the sale.
 */
@Service
class SeatSaleService {

    private final RedisInventory redis;
    private final SeatRepository seats;
    private final SaleStore store;

    SeatSaleService(RedisInventory redis, SeatRepository seats, SaleStore store) {
        this.redis = redis;
        this.seats = seats;
        this.store = store;
    }

    void confirm(ConfirmSeat command) {
        // Ask MySQL first: if Redis lost its data, it would wrongly say this buyer no longer holds the seat.
        boolean alreadySold = seats.findSoldOrderRef(command.seatId()).filter(command.orderRef()::equals).isPresent();
        if (alreadySold) return;

        if (redis.confirm(command.eventId(), command.seatId(), command.userId(), command.orderRef())) {
            store.sell(command);
        } else {
            store.reject(command);
        }
    }
}
