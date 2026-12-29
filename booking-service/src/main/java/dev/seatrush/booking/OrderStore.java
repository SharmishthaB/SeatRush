package dev.seatrush.booking;

import java.time.Instant;

import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import dev.seatrush.common.events.SeatEvent;
import dev.seatrush.common.events.SeatHeld;
import dev.seatrush.common.outbox.Outbox;

/** Every change to an order. A move works only from the expected state, so repeated and late messages do nothing (decision 024). */
@Repository
class OrderStore {

    private final OrderRepository orders;
    private final Outbox outbox;

    OrderStore(OrderRepository orders, Outbox outbox) {
        this.orders = orders;
        this.outbox = outbox;
    }

    @Transactional
    public void create(SeatHeld held) {
        orders.insertIfAbsent(held.orderRef(), held.eventId(), held.seatId(), held.userId(), held.expiresAt(), Instant.now());
    }

    /** False if the order wasn't in state "from"; then nothing changed. */
    @Transactional
    public boolean move(String orderRef, OrderStatus from, OrderStatus to) {
        return orders.move(orderRef, from, to, Instant.now()) == 1;
    }

    /** Also queues a command for inventory-service, in the same transaction and only if the order really moved. */
    @Transactional
    public boolean move(String orderRef, OrderStatus from, OrderStatus to, SeatEvent command) {
        boolean moved = move(orderRef, from, to);
        if (moved) outbox.add(command);
        return moved;
    }
}
