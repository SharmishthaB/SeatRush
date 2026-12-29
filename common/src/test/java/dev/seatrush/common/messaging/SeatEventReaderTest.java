package dev.seatrush.common.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.stream.Stream;

import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

import dev.seatrush.common.events.ConfirmSeat;
import dev.seatrush.common.events.ReleaseSeat;
import dev.seatrush.common.events.SeatEvent;
import dev.seatrush.common.events.SeatHeld;
import dev.seatrush.common.events.SeatRejected;
import dev.seatrush.common.events.SeatSold;
import tools.jackson.databind.json.JsonMapper;

class SeatEventReaderTest {

    private static final Instant AT = Instant.parse("2026-12-30T10:00:00.123Z");
    private final JsonMapper json = new JsonMapper();
    private final SeatEventReader reader = new SeatEventReader(json);

    static Stream<SeatEvent> everyType() {
        return Stream.of(
                new SeatHeld("e", "s", "o", "u", AT, AT.plusSeconds(300)),
                new SeatSold("e", "s", "o", "u", AT),
                new SeatRejected("e", "s", "o", "u", AT),
                new ConfirmSeat("e", "s", "o", "u", AT),
                new ReleaseSeat("e", "s", "o", "u", AT));
    }

    @ParameterizedTest
    @MethodSource("everyType")
    void readsEveryType(SeatEvent event) {
        assertThat(reader.read(message(event.getClass().getSimpleName(), json.writeValueAsString(event)))).isEqualTo(event);
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"SeatExploded", ""})
    void missingOrUnknownTypeIsUnreadable(String type) {
        assertUnreadable(type, json.writeValueAsString(new SeatSold("e", "s", "o", "u", AT)));
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"{not json", "", "null", "[]"})
    void badJsonIsUnreadable(String payload) {
        assertUnreadable("SeatSold", payload);
    }

    /** SeatHeld messages from before M4 have no expiresAt; without it a payment deadline can't be checked. */
    @Test
    void heldWithoutExpiryIsUnreadable() {
        String start = "{\"eventId\":\"e\",\"seatId\":\"s\",\"orderRef\":\"o\",\"userId\":\"u\",\"at\":\"" + AT + "\"";
        assertUnreadable("SeatHeld", start + "}");
        assertUnreadable("SeatHeld", start + ",\"expiresAt\":null}");
    }

    private void assertUnreadable(String type, String payload) {
        assertThatThrownBy(() -> reader.read(message(type, payload))).isInstanceOf(UnreadableMessageException.class);
    }

    private static ConsumerRecord<String, String> message(String type, String payload) {
        var message = new ConsumerRecord<>("seat-events", 0, 0L, "e", payload);
        if (type != null) message.headers().add("eventType", type.getBytes(StandardCharsets.UTF_8));
        return message;
    }
}
