package dev.seatrush.payment;

import static dev.seatrush.payment.PaymentStatus.AUTHORIZED;
import static dev.seatrush.payment.PaymentStatus.DECLINED;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class PaymentsTest {

    /** Every starting state with every action. INVALID means the call is refused and the state stays as it was. */
    @ParameterizedTest(name = "{0} + {1} = {2}")
    @CsvSource({
            "NONE,       authorize, AUTHORIZED",
            "NONE,       capture,   INVALID",
            "NONE,       cancel,    CANCELLED",
            "AUTHORIZED, authorize, AUTHORIZED",
            "AUTHORIZED, capture,   CAPTURED",
            "AUTHORIZED, cancel,    CANCELLED",
            "DECLINED,   authorize, DECLINED",
            "DECLINED,   capture,   INVALID",
            "DECLINED,   cancel,    DECLINED",
            "CAPTURED,   authorize, INVALID",
            "CAPTURED,   capture,   CAPTURED",
            "CAPTURED,   cancel,    INVALID",
            "CANCELLED,  authorize, INVALID",
            "CANCELLED,  capture,   INVALID",
            "CANCELLED,  cancel,    CANCELLED"})
    void everyStateAndAction(String start, String action, String expected) {
        Payments payments = paymentsIn(start);

        if (expected.equals("INVALID")) {
            assertThatThrownBy(() -> run(payments, action)).isInstanceOf(InvalidPaymentStateException.class);
        } else {
            assertThat(run(payments, action)).isEqualTo(PaymentStatus.valueOf(expected));
        }
    }

    @Test
    void newPaymentIsDeclinedWhenRateIsOne() {
        assertThat(new Payments(1).authorize("o1")).isEqualTo(DECLINED);
    }

    /** Without an atomic check-and-set, copies of one call could each roll the dice and disagree. */
    @Test
    void parallelAuthorizeDecidesOnce() throws Exception {
        Payments payments = new Payments(0.5);
        for (int order = 0; order < 50; order++) {
            String orderRef = "o" + order;
            List<Callable<PaymentStatus>> copies = new ArrayList<>();
            for (int i = 0; i < 100; i++) copies.add(() -> payments.authorize(orderRef));

            Set<PaymentStatus> answers = new HashSet<>();
            try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
                for (Future<PaymentStatus> answer : pool.invokeAll(copies)) answers.add(answer.get());
            }
            assertThat(answers).as(orderRef).hasSize(1).isSubsetOf(AUTHORIZED, DECLINED);
        }
    }

    @ParameterizedTest
    @ValueSource(doubles = {-0.1, 1.1, Double.NaN})
    void impossibleDeclineRateIsRefused(double rate) {
        assertThatThrownBy(() -> new Payments(rate)).isInstanceOf(IllegalArgumentException.class);
    }

    private static Payments paymentsIn(String state) {
        Payments payments = new Payments(state.equals("DECLINED") ? 1 : 0);
        switch (state) {
            case "NONE" -> { }
            case "AUTHORIZED", "DECLINED" -> payments.authorize("o1");
            case "CAPTURED" -> {
                payments.authorize("o1");
                payments.capture("o1");
            }
            case "CANCELLED" -> payments.cancel("o1");
            default -> throw new IllegalArgumentException(state);
        }
        return payments;
    }

    private static PaymentStatus run(Payments payments, String action) {
        return switch (action) {
            case "authorize" -> payments.authorize("o1");
            case "capture" -> payments.capture("o1");
            case "cancel" -> payments.cancel("o1");
            default -> throw new IllegalArgumentException(action);
        };
    }
}
