package dev.seatrush.baseline;

import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;

@Entity
public class Seat {

    public enum Status { AVAILABLE, SOLD }

    @Id
    private String id;
    private String eventId;
    private String label;
    @Enumerated(EnumType.STRING)
    private Status status;
    private String ownerUserId;

    protected Seat() {
        // required by JPA
    }

    Seat(String id, String eventId, String label) {
        this.id = id;
        this.eventId = eventId;
        this.label = label;
        this.status = Status.AVAILABLE;
    }

    boolean isAvailable() {
        return status == Status.AVAILABLE;
    }

    void sellTo(String userId) {
        if (!isAvailable()) {
            throw new IllegalStateException("Seat " + id + " is already sold");
        }
        this.status = Status.SOLD;
        this.ownerUserId = userId;
    }

    String getId() {
        return id;
    }
}
