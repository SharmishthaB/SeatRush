package dev.seatrush.payment;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.ThreadLocalRandom;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * All payments, one per order. Repeating an action returns the stored result, so callers can retry safely.
 * compute() is atomic per key, so two calls for one order can't both decide.
 */
@Component
class Payments {

    // shortcut: payments are lost on restart, use a database if the mock must survive one.
    private final ConcurrentMap<String, PaymentStatus> byOrder = new ConcurrentHashMap<>();
    private final double declineRate;

    Payments(@Value("${seatrush.payment.decline-rate}") double declineRate) {
        if (!(declineRate >= 0 && declineRate <= 1)) { // written this way round so NaN is refused too
            throw new IllegalArgumentException("decline-rate must be 0.0 to 1.0, was " + declineRate);
        }
        this.declineRate = declineRate;
    }

    PaymentStatus authorize(String orderRef) {
        return byOrder.compute(orderRef, (ref, current) -> switch (current) {
            case null -> ThreadLocalRandom.current().nextDouble() < declineRate
                    ? PaymentStatus.DECLINED : PaymentStatus.AUTHORIZED;
            case AUTHORIZED, DECLINED -> current;
            case CAPTURED, CANCELLED -> throw new InvalidPaymentStateException("authorize", ref, current);
        });
    }

    PaymentStatus capture(String orderRef) {
        return byOrder.compute(orderRef, (ref, current) -> switch (current) {
            case AUTHORIZED, CAPTURED -> PaymentStatus.CAPTURED;
            case null, default -> throw new InvalidPaymentStateException("capture", ref, current);
        });
    }

    /** Cancelling an unknown payment stores CANCELLED, which blocks an authorize call that arrives later. */
    PaymentStatus cancel(String orderRef) {
        return byOrder.compute(orderRef, (ref, current) -> switch (current) {
            case null -> PaymentStatus.CANCELLED;
            case AUTHORIZED, CANCELLED -> PaymentStatus.CANCELLED;
            case DECLINED -> PaymentStatus.DECLINED; // nothing was reserved, so nothing to undo
            case CAPTURED -> throw new InvalidPaymentStateException("cancel", ref, current);
        });
    }
}
