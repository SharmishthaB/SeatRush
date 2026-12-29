package dev.seatrush.payment;

import java.time.Duration;
import java.util.Map;
import java.util.function.Function;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** The order number in the path is the idempotency key. */
@RestController
@RequestMapping("/api/payments/{orderRef}")
class PaymentController {

    private final Payments payments;
    private final Duration latency;

    PaymentController(Payments payments, @Value("${seatrush.payment.latency-ms}") long latencyMs) {
        this.payments = payments;
        this.latency = Duration.ofMillis(latencyMs);
    }

    @PostMapping("/authorize")
    Map<String, String> authorize(@PathVariable String orderRef) throws InterruptedException {
        return reply(orderRef, payments::authorize);
    }

    @PostMapping("/capture")
    Map<String, String> capture(@PathVariable String orderRef) throws InterruptedException {
        return reply(orderRef, payments::capture);
    }

    @PostMapping("/cancel")
    Map<String, String> cancel(@PathVariable String orderRef) throws InterruptedException {
        return reply(orderRef, payments::cancel);
    }

    /** Waits after the change, not before: a caller that gives up waiting gets a real "lost reply". */
    private Map<String, String> reply(String orderRef, Function<String, PaymentStatus> action) throws InterruptedException {
        if (orderRef.isBlank() || orderRef.length() > 36) {
            throw new IllegalArgumentException("orderRef must be 1 to 36 characters");
        }
        PaymentStatus status = action.apply(orderRef);
        Thread.sleep(latency);
        return Map.of("orderRef", orderRef, "status", status.name());
    }

    @ExceptionHandler(InvalidPaymentStateException.class)
    ResponseEntity<Map<String, String>> invalidState(InvalidPaymentStateException e) {
        return ResponseEntity.status(409).body(Map.of("error", "INVALID_STATE"));
    }

    @ExceptionHandler(IllegalArgumentException.class)
    ResponseEntity<Map<String, String>> badRequest(IllegalArgumentException e) {
        return ResponseEntity.badRequest().body(Map.of("error", "BAD_REQUEST", "message", e.getMessage()));
    }
}
