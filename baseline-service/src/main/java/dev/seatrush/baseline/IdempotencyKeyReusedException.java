package dev.seatrush.baseline;

/** The same Idempotency-Key was sent with a different user, event or seat than its first use. */
class IdempotencyKeyReusedException extends RuntimeException {

    IdempotencyKeyReusedException(String idempotencyKey) {
        super("Idempotency-Key " + idempotencyKey + " was already used for a different request");
    }
}
