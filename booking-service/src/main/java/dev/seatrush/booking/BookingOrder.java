package dev.seatrush.booking;

import java.time.Instant;

import jakarta.persistence.Entity;
import jakarta.persistence.Id;

import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/** Read-only view of an order. Every change goes through OrderRepository's conditional updates, never through setters. */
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

    String getOrderRef() { return orderRef; }
    String getEventId() { return eventId; }
    String getSeatId() { return seatId; }
    String getUserId() { return userId; }
    OrderStatus getStatus() { return status; }
    Instant getHoldExpiresAt() { return holdExpiresAt; }
}
