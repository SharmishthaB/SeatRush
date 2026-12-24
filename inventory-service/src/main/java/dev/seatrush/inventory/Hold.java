package dev.seatrush.inventory;

import java.time.Instant;

import jakarta.persistence.Entity;
import jakarta.persistence.Id;

/** A seat reserved for one order until expiresAt. Redis enforces it; this row is the durable record. */
@Entity
public class Hold {

    @Id
    private String orderRef;
    private String idempotencyKey;
    private String userId;
    private String eventId;
    private String seatId;
    private Instant createdAt;
    private Instant expiresAt;

    protected Hold() {
        // required by JPA
    }

    Hold(String orderRef, String idempotencyKey, String userId, String eventId, String seatId,
         Instant createdAt, Instant expiresAt) {
        this.orderRef = orderRef;
        this.idempotencyKey = idempotencyKey;
        this.userId = userId;
        this.eventId = eventId;
        this.seatId = seatId;
        this.createdAt = createdAt;
        this.expiresAt = expiresAt;
    }

    /** True if a new request with this key asks for exactly what the stored one did (decision 010). */
    boolean isSameRequest(String userId, String eventId, String seatId) {
        return this.userId.equals(userId) && this.eventId.equals(eventId) && this.seatId.equals(seatId);
    }

    String status(Instant now) {
        return expiresAt.isAfter(now) ? "HELD" : "EXPIRED";
    }

    String getOrderRef() { return orderRef; }
    String getUserId() { return userId; }
    String getEventId() { return eventId; }
    String getSeatId() { return seatId; }
    Instant getCreatedAt() { return createdAt; }
    Instant getExpiresAt() { return expiresAt; }
}
