package dev.seatrush.inventory;

import jakarta.persistence.Entity;
import jakarta.persistence.Id;

@Entity
public class Seat {

    @Id
    private String id;
    private String eventId;
    private String label;

    protected Seat() {
        // required by JPA
    }

    Seat(String id, String eventId, String label) {
        this.id = id;
        this.eventId = eventId;
        this.label = label;
    }

    String getId() {
        return id;
    }
}
