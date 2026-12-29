package dev.seatrush.inventory;

import jakarta.persistence.EntityManager;

import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import dev.seatrush.common.events.SeatHeld;
import dev.seatrush.common.outbox.Outbox;

/**
 * Writes the hold and its SeatHeld outbox row in ONE transaction (transactional outbox).
 * A separate bean from HoldService so Spring's @Transactional proxy applies.
 * @Repository makes Spring translate JPA errors into DataIntegrityViolationException etc.
 */
@Repository
class HoldStore {

    private final EntityManager em;
    private final Outbox outbox;

    HoldStore(EntityManager em, Outbox outbox) {
        this.em = em;
        this.outbox = outbox;
    }

    @Transactional
    public void save(Hold hold) {
        // persist, not merge: a duplicate order_ref must fail, never overwrite an existing hold.
        em.persist(hold);
        outbox.add(new SeatHeld(hold.getEventId(), hold.getSeatId(), hold.getOrderRef(), hold.getUserId(),
                hold.getCreatedAt(), hold.getExpiresAt()));
        em.flush(); // surface constraint violations here, inside the translated call
    }
}
