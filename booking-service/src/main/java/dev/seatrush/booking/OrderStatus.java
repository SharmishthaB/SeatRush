package dev.seatrush.booking;

/** Where an order is in the saga. The -ING states are waiting for something; the others are final. */
enum OrderStatus {
    /** Reserving the money. */
    AUTHORIZING,
    /** Money reserved; waiting for inventory-service to sell the seat. */
    CONFIRMING,
    /** Seat sold; taking the money. From here on we only retry, never undo. */
    CAPTURING,
    /** Seat lost; giving the reserved money back. */
    CANCELLING,
    CONFIRMED,
    DECLINED,
    CANCELLED,
    /** Seat sold but the money could not be taken; a person must look at it (decision 023). */
    CAPTURE_FAILED
}
