package dev.seatrush.inventory;

/** 409: TAKEN, LIMIT_EXCEEDED, or IN_PROGRESS (a retry arrived while the first copy is still saving). */
class HoldConflictException extends RuntimeException {

    private final String error;

    HoldConflictException(String error) {
        super(error);
        this.error = error;
    }

    String error() {
        return error;
    }
}
