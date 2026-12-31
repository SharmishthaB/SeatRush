package dev.seatrush.booking;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.Executors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClientException;

import dev.seatrush.common.events.ConfirmSeat;
import dev.seatrush.common.events.ReleaseSeat;

/**
 * Makes the payment call each order is waiting for, then moves the order on.
 * Before the seat is sold, a failure is undone (cancel). After it, we only retry (capture).
 */
@Component
class PaymentWorker {

    static final int MAX_CAPTURE_ATTEMPTS = 10;
    private static final Logger log = LoggerFactory.getLogger(PaymentWorker.class);

    private final OrderStore orders;
    private final PaymentClient payments;
    private final int batchSize;

    PaymentWorker(OrderStore orders, PaymentClient payments, @Value("${seatrush.worker.batch-size}") int batchSize) {
        this.orders = orders;
        this.payments = payments;
        this.batchSize = batchSize;
    }

    @Scheduled(fixedDelayString = "${seatrush.worker.poll-ms}")
    void runAll() {
        while (runOnce() == batchSize) {
            // A full batch means more orders may be waiting (bug 019).
        }
    }

    /** Claims a batch in a short transaction, then calls payment-service in parallel with no transaction open. Returns its size. */
    int runOnce() {
        List<BookingOrder> due = orders.claimDue(batchSize);
        try (var threads = Executors.newVirtualThreadPerTaskExecutor()) {
            // execute, not submit: submit would hide any error that handle() doesn't catch (bug 023).
            for (BookingOrder order : due) threads.execute(() -> handle(order));
        } // close() waits until every call has finished
        return due.size();
    }

    private void handle(BookingOrder order) {
        try {
            switch (order.getStatus()) {
                case AUTHORIZING -> authorize(order);
                case CAPTURING -> capture(order);
                case CANCELLING -> cancel(order);
                default -> throw new IllegalStateException("No payment call for status " + order.getStatus());
            }
        } catch (RestClientException e) {
            retryLater(order, e);
        } catch (RuntimeException e) {
            // Not a payment failure (e.g. MySQL is down). The order is picked up again when its lease runs out.
            log.error("Order {} in {} failed unexpectedly", order.getOrderRef(), order.getStatus(), e);
        }
    }

    private void authorize(BookingOrder order) {
        Instant now = Instant.now();
        if (!now.isBefore(order.getHoldExpiresAt())) {
            // Too late to win the seat. An earlier call without a reply may have reserved money, so cancel it.
            orders.move(order.getOrderRef(), OrderStatus.AUTHORIZING, OrderStatus.CANCELLING);
            return;
        }
        PaymentStatus result;
        try {
            result = payments.authorize(order.getOrderRef());
        } catch (HttpClientErrorException.Conflict e) {
            log.warn("Authorization refused for order {}, cancelling", order.getOrderRef());
            orders.move(order.getOrderRef(), OrderStatus.AUTHORIZING, OrderStatus.CANCELLING);
            return;
        }
        switch (result) {
            case AUTHORIZED -> orders.move(order.getOrderRef(), OrderStatus.AUTHORIZING, OrderStatus.CONFIRMING,
                    new ConfirmSeat(order.getEventId(), order.getSeatId(), order.getOrderRef(), order.getUserId(), now));
            case DECLINED -> orders.move(order.getOrderRef(), OrderStatus.AUTHORIZING, OrderStatus.DECLINED,
                    new ReleaseSeat(order.getEventId(), order.getSeatId(), order.getOrderRef(), order.getUserId(), now));
            case CAPTURED, CANCELLED -> throw unexpected("authorize", result);
        }
    }

    private void capture(BookingOrder order) {
        PaymentStatus result;
        try {
            result = payments.capture(order.getOrderRef());
        } catch (HttpClientErrorException.Conflict e) {
            parkFailedCapture(order, e); // refused, so trying again can't help
            return;
        }
        if (result != PaymentStatus.CAPTURED) throw unexpected("capture", result);
        orders.move(order.getOrderRef(), OrderStatus.CAPTURING, OrderStatus.CONFIRMED);
    }

    private void cancel(BookingOrder order) {
        PaymentStatus result = payments.cancel(order.getOrderRef());
        switch (result) {
            case CANCELLED, DECLINED -> orders.move(order.getOrderRef(), OrderStatus.CANCELLING, OrderStatus.CANCELLED);
            case AUTHORIZED, CAPTURED -> throw unexpected("cancel", result);
        }
    }

    private void retryLater(BookingOrder order, RestClientException e) {
        if (order.getStatus() == OrderStatus.CAPTURING && order.getAttempts() >= MAX_CAPTURE_ATTEMPTS) {
            parkFailedCapture(order, e);
            return;
        }
        Duration wait = backOff(order.getAttempts());
        log.warn("Payment call for order {} in {} failed (attempt {}), next try in {}s: {}",
                order.getOrderRef(), order.getStatus(), order.getAttempts(), wait.toSeconds(), e.toString());
        orders.retryAt(order.getOrderRef(), order.getStatus(), Instant.now().plus(wait));
    }

    /** The seat stays sold. A person has to look at this order (decision 023). */
    private void parkFailedCapture(BookingOrder order, RestClientException e) {
        log.error("Capture failed for sold order {} after {} attempts, needs a person", order.getOrderRef(), order.getAttempts(), e);
        orders.move(order.getOrderRef(), OrderStatus.CAPTURING, OrderStatus.CAPTURE_FAILED);
    }

    /** 1s, 2s, 4s, 8s, 16s, then 30s each time. */
    private static Duration backOff(int attempts) {
        int doublings = Math.min(attempts - 1, 5);
        return Duration.ofSeconds(Math.min(1L << doublings, 30));
    }

    private static IllegalStateException unexpected(String action, PaymentStatus result) {
        return new IllegalStateException("Unexpected answer to " + action + ": " + result);
    }
}
