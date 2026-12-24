package dev.seatrush.inventory;

import java.time.Instant;

import jakarta.persistence.EntityManager;

import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import dev.seatrush.common.events.SeatHeld;
import tools.jackson.databind.json.JsonMapper;

/**
 * Writes the hold and its SeatHeld outbox row in ONE transaction (transactional outbox).
 * A separate bean from HoldService so Spring's @Transactional proxy applies.
 * @Repository makes Spring translate JPA errors into DataIntegrityViolationException etc.
 */
@Repository
class HoldStore {

    private final EntityManager em;
    private final JsonMapper json;

    HoldStore(EntityManager em, JsonMapper json) {
        this.em = em;
        this.json = json;
    }

    @Transactional
    public void save(Hold hold) {
        // persist, not merge: a duplicate order_ref must fail, never overwrite an existing hold.
        em.persist(hold);
        var event = new SeatHeld(hold.getEventId(), hold.getSeatId(), hold.getOrderRef(), hold.getUserId(), hold.getCreatedAt());
        em.persist(new OutboxEvent(hold.getEventId(), "SeatHeld", json.writeValueAsString(event), hold.getCreatedAt()));
        em.flush(); // surface constraint violations here, inside the translated call
    }
}
