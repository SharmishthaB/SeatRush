package dev.seatrush.payment;

/** The payment's current state doesn't allow this action, e.g. capturing money that was never authorized. */
class InvalidPaymentStateException extends RuntimeException {

    InvalidPaymentStateException(String action, String orderRef, PaymentStatus current) {
        super("Can't " + action + " payment " + orderRef + " in state " + current);
    }
}
