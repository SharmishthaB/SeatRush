package dev.seatrush.booking;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import dev.seatrush.common.events.SeatEvent;
import dev.seatrush.common.events.SeatHeld;
import dev.seatrush.common.outbox.Outbox;

/** Every change to an order. A move works only from the expected state, so repeated and late messages do nothing (decision 024). */
@Repository
class OrderStore {

    /** How long a worker has an order to itself. Longer than a payment call can take (PaymentClient: 1s + 3s). */
    static final Duration LEASE = Duration.ofSeconds(10);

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

    /**
     * Takes due orders and pushes their next attempt 10s ahead, so no other worker takes them meanwhile.
     * If this worker dies, that time passes and the order is due again.
     * READ_COMMITTED, because MySQL's default level would also block new orders from being added (bug 010).
     */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public List<BookingOrder> claimDue(int limit) {
        Instant now = Instant.now();
        List<BookingOrder> due = new ArrayList<>();
        // Sold but unpaid seats first, then buyers whose hold is running out.
        for (OrderStatus status : List.of(OrderStatus.CAPTURING, OrderStatus.AUTHORIZING, OrderStatus.CANCELLING)) {
            due.addAll(orders.findDue(status.name(), now, limit - due.size()));
        }
        due.forEach(order -> order.lease(now.plus(LEASE))); // saved on commit
        return due;
    }

    @Transactional
    public void retryAt(String orderRef, OrderStatus expected, Instant when) {
        orders.retryAt(orderRef, expected, when);
    }
}
