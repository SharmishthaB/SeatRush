package dev.seatrush.common.messaging;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Map;
import java.util.stream.Collectors;

import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.header.Header;
import org.springframework.stereotype.Component;

import dev.seatrush.common.events.SeatEvent;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

/** Turns a Kafka message back into a SeatEvent, using the eventType header (decision 019). */
@Component
public class SeatEventReader {

    /** "SeatHeld" to SeatHeld.class, and so on for every permitted type. */
    private static final Map<String, Class<?>> TYPES = Arrays.stream(SeatEvent.class.getPermittedSubclasses())
            .collect(Collectors.toMap(Class::getSimpleName, type -> type));

    private final JsonMapper json;

    public SeatEventReader(JsonMapper json) {
        // By default Jackson fills a missing record field with null, which would only fail later on.
        this.json = json.rebuild()
                .enable(DeserializationFeature.FAIL_ON_MISSING_CREATOR_PROPERTIES)
                .enable(DeserializationFeature.FAIL_ON_NULL_CREATOR_PROPERTIES)
                .build();
    }

    public SeatEvent read(ConsumerRecord<String, String> message) {
        Header header = message.headers().lastHeader("eventType");
        String name = header == null ? null : new String(header.value(), StandardCharsets.UTF_8);
        Class<?> type = name == null ? null : TYPES.get(name);
        if (type == null) throw new UnreadableMessageException("Missing or unknown eventType: " + name);
        if (message.value() == null) throw new UnreadableMessageException(name + " has no body");
        try {
            SeatEvent event = (SeatEvent) json.readValue(message.value(), type);
            if (event == null) throw new UnreadableMessageException(name + " body is null"); // the JSON text "null"
            return event;
        } catch (JacksonException e) {
            throw new UnreadableMessageException("Can't read " + name, e);
        }
    }
}
