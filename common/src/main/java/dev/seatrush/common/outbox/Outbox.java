package dev.seatrush.common.outbox;

import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import dev.seatrush.common.events.SeatEvent;
import tools.jackson.databind.json.JsonMapper;

/** Queues a message for Kafka in the caller's transaction, so the data change and its message are saved together or not at all. */
@Component
public class Outbox {

    private final OutboxRepository rows;
    private final JsonMapper json;

    Outbox(OutboxRepository rows, JsonMapper json) {
        this.rows = rows;
        this.json = json;
    }

    /** MANDATORY: throws if the caller has no transaction, because then the outbox would guarantee nothing. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void add(SeatEvent event) {
        rows.save(new OutboxEvent(event.eventId(), event.getClass().getSimpleName(), json.writeValueAsString(event), event.at()));
    }
}
