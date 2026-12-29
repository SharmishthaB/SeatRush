package dev.seatrush.common.messaging;

/** Kafka topic names. Records are keyed by eventId, so one concert's messages stay in order. */
public final class Topics {

    /** inventory-service to booking-service: what happened to a seat. */
    public static final String SEAT_EVENTS = "seat-events";
    /** booking-service to inventory-service: what to do with a seat. */
    public static final String SEAT_COMMANDS = "seat-commands";

    private Topics() {
    }
}
