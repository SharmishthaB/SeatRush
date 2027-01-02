package dev.seatrush.inventory;

/** Ways in which Redis can disagree with MySQL. */
enum Drift {
    /** Held in Redis, never saved in MySQL. */
    STRANDED,
    SALE_MISSING,
    HOLD_MISSING,
    /** Missing from the event's seat list, so nobody can claim the seat. */
    SEAT_NOT_LISTED,
    /** MySQL has a live hold, but Redis gave the seat to a newer buyer. Only counted: the final sale picks one of them. */
    HOLD_CONFLICT,
    /** Only counted: the sale may be halfway, and Kafka retries it. */
    SOLD_ONLY_IN_REDIS
}
