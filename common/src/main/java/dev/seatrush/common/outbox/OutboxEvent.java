package dev.seatrush.common.outbox;

import java.time.Instant;

import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/** One event waiting to be relayed to Kafka (transactional outbox, decision 015). */
@Entity
@Table(name = "outbox")
public class OutboxEvent {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    private String aggregateId;
    private String eventType;
    @JdbcTypeCode(SqlTypes.JSON)
    private String payload;
    private Instant createdAt;
    private Instant sentAt;

    protected OutboxEvent() {
        // required by JPA
    }

    OutboxEvent(String aggregateId, String eventType, String payload, Instant createdAt) {
        this.aggregateId = aggregateId;
        this.eventType = eventType;
        this.payload = payload;
        this.createdAt = createdAt;
    }

    void markSent(Instant at) {
        this.sentAt = at;
    }

    Long getId() { return id; }
    String getAggregateId() { return aggregateId; }
    String getEventType() { return eventType; }
    String getPayload() { return payload; }
    Instant getSentAt() { return sentAt; }
}
