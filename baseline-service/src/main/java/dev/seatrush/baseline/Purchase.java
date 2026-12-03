package dev.seatrush.baseline;

import java.time.Instant;

import jakarta.persistence.Entity;
import jakarta.persistence.Id;

/** The stored result of one request, keyed by its Idempotency-Key, so a retry gets the same answer. */
@Entity
public class Purchase {

    @Id
    private String idempotencyKey;
    private String userId;
    private String eventId;
    private String seatId;
    private String outcome;
    private Instant createdAt;

    protected Purchase() {
        // required by JPA
    }

    Purchase(String idempotencyKey, String userId, String eventId, String seatId, String outcome) {
        this.idempotencyKey = idempotencyKey;
        this.userId = userId;
        this.eventId = eventId;
        this.seatId = seatId;
        this.outcome = outcome;
        this.createdAt = Instant.now();
    }

    /** True if a new request with this key asks for exactly what the stored one did. */
    boolean isSameRequest(String userId, String eventId, String seatId) {
        return this.userId.equals(userId) && this.eventId.equals(eventId) && this.seatId.equals(seatId);
    }

    String getSeatId() {
        return seatId;
    }

    String getOutcome() {
        return outcome;
    }
}
