package dev.seatrush.inventory;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.KafkaException;
import org.springframework.kafka.core.ConsumerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

import dev.seatrush.common.events.SeatHeld;
import tools.jackson.databind.json.JsonMapper;

// Poll interval of 1h: only the first run at startup is automatic; tests call relayBatch() themselves.
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "seatrush.outbox.poll-ms=3600000",
        "spring.kafka.consumer.auto-offset-reset=earliest"})
@Import(TestcontainersConfig.class)
class OutboxRelayIT {

    @LocalServerPort int port;
    @Autowired JsonMapper json;
    @Autowired JdbcTemplate jdbc;
    @Autowired OutboxRelay relay;
    @Autowired ConsumerFactory<String, String> consumers;
    // Raw type: Boot registers the bean as KafkaTemplate<?, ?>, and spy matching is strict about generics.
    @SuppressWarnings("rawtypes") @MockitoSpyBean KafkaTemplate kafka;
    InventoryApi api;
    String eventId;

    @BeforeEach
    void setUp() {
        api = new InventoryApi(port, json);
        eventId = UUID.randomUUID().toString();
    }

    private String holdOneSeat() {
        String seatId = api.seed(eventId, 1).getFirst();
        var res = api.hold(eventId, seatId, "user-1", eventId + "-k1");
        assertThat(res.statusCode()).as(res.body()).isEqualTo(200);
        return api.body(res).get("orderRef").asString();
    }

    private Instant sentAt() {
        return jdbc.queryForObject("SELECT sent_at FROM outbox WHERE aggregate_id = ?", Instant.class, eventId);
    }

    @Test
    void heldSeatEventReachesKafka() {
        String orderRef = holdOneSeat();

        assertThat(relay.relayBatch()).isGreaterThanOrEqualTo(1);
        assertThat(sentAt()).isNotNull();

        try (var consumer = consumers.createConsumer("test-" + UUID.randomUUID(), null)) {
            consumer.subscribe(List.of(OutboxRelay.TOPIC));
            ConsumerRecord<String, String> found = null;
            long deadline = System.currentTimeMillis() + 10_000;
            while (found == null && System.currentTimeMillis() < deadline) {
                for (var rec : consumer.poll(Duration.ofMillis(500))) {
                    if (rec.value().contains(orderRef)) found = rec;
                }
            }
            assertThat(found).as("SeatHeld for %s on %s", orderRef, OutboxRelay.TOPIC).isNotNull();
            assertThat(found.key()).isEqualTo(eventId);
            SeatHeld event = json.readValue(found.value(), SeatHeld.class);
            assertThat(event.orderRef()).isEqualTo(orderRef);
            assertThat(event.eventId()).isEqualTo(eventId);
        }
    }

    @Test
    void kafkaFailureLeavesRowUnsent() {
        holdOneSeat();
        relay.relayBatch(); // flush rows other tests may have left, so the counts below are only ours
        jdbc.update("UPDATE outbox SET sent_at = NULL WHERE aggregate_id = ?", eventId);

        doReturn(CompletableFuture.failedFuture(new KafkaException("broker down")))
                .when(kafka).send(anyString(), any(), any());
        assertThat(relay.relayBatch()).isZero();
        assertThat(sentAt()).isNull();

        reset(kafka); // Kafka is back
        assertThat(relay.relayBatch()).isEqualTo(1);
        assertThat(sentAt()).isNotNull();
    }

    @Test
    void unreachableBrokerStopsBatchAtFirstSend() {
        List<String> seats = api.seed(eventId, 2);
        api.hold(eventId, seats.get(0), "user-1", eventId + "-k1");
        api.hold(eventId, seats.get(1), "user-1", eventId + "-k2");
        relay.relayBatch(); // flush leftovers from other tests
        jdbc.update("UPDATE outbox SET sent_at = NULL WHERE aggregate_id = ?", eventId);

        // A missing broker makes send() itself throw after max.block.ms; each extra call would block again.
        doThrow(new KafkaException("no broker")).when(kafka).send(anyString(), any(), any());
        clearInvocations(kafka);
        assertThat(relay.relayBatch()).isZero();

        verify(kafka, times(1)).send(anyString(), any(), any());
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM outbox WHERE aggregate_id = ? AND sent_at IS NULL",
                Integer.class, eventId)).isEqualTo(2);
        reset(kafka);
    }
}
