package dev.seatrush.common.events;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import org.junit.jupiter.api.Test;

class SeatEventTest {

    private static final Instant AT = Instant.parse("2026-11-26T10:00:00Z");

    // No "default" branch on purpose: if a new event type is added to the sealed
    // interface and not handled here, this file stops compiling.
    static String describe(SeatEvent event) {
        return switch (event) {
            case SeatHeld e -> "SeatHeld";
            case SeatReleased e -> "SeatReleased";
            case PaymentSucceeded e -> "PaymentSucceeded";
            case PaymentFailed e -> "PaymentFailed";
            case BookingConfirmed e -> "BookingConfirmed";
        };
    }

    @Test
    void switchCoversEveryEventType() {
        assertThat(describe(new SeatHeld("e1", "s1", "o1", "u1", AT))).isEqualTo("SeatHeld");
        assertThat(describe(new SeatReleased("e1", "s1", "o1", "u1", AT))).isEqualTo("SeatReleased");
        assertThat(describe(new PaymentSucceeded("e1", "s1", "o1", "u1", AT))).isEqualTo("PaymentSucceeded");
        assertThat(describe(new PaymentFailed("e1", "s1", "o1", "u1", AT, "card declined"))).isEqualTo("PaymentFailed");
        assertThat(describe(new BookingConfirmed("e1", "s1", "o1", "u1", AT))).isEqualTo("BookingConfirmed");
    }

    @Test
    void recordsWithSameValuesAreEqual() {
        assertThat(new SeatHeld("e1", "s1", "o1", "u1", AT))
                .isEqualTo(new SeatHeld("e1", "s1", "o1", "u1", AT));
    }
}
