package dev.seatrush.booking;

import java.time.Instant;

import jakarta.persistence.Entity;
import jakarta.persistence.Id;

import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/** An order. Its status changes only through OrderRepository's conditional updates, never through a setter. */
@Entity
public class BookingOrder {

    @Id
    private String orderRef;
    private String eventId;
    private String seatId;
    private String userId;
    @JdbcTypeCode(SqlTypes.VARCHAR) // store the name as text instead of a MySQL ENUM column
    private OrderStatus status;
    private Instant holdExpiresAt;
    private int attempts;
    private Instant nextAttemptAt;
    private Instant createdAt;

    protected BookingOrder() {
        // required by JPA
    }

    /** Only for OrderStore.claimDue, which has locked this row. */
    void lease(Instant until) {
        attempts++;
        nextAttemptAt = until;
    }

    String getOrderRef() { return orderRef; }
    String getEventId() { return eventId; }
    String getSeatId() { return seatId; }
    String getUserId() { return userId; }
    OrderStatus getStatus() { return status; }
    Instant getHoldExpiresAt() { return holdExpiresAt; }
    int getAttempts() { return attempts; }
}
