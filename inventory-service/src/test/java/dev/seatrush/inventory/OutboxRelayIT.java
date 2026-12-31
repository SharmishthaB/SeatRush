package dev.seatrush.inventory;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.producer.ProducerRecord;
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

import dev.seatrush.admission.AdmissionTokens;
import dev.seatrush.common.events.SeatHeld;
import dev.seatrush.common.messaging.Topics;
import dev.seatrush.common.outbox.OutboxRelay;
import tools.jackson.databind.json.JsonMapper;

// Poll interval of 1h: only the first run at startup is automatic; tests call relayBatch() themselves.
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "seatrush.outbox.poll-ms=3600000",
        "seatrush.outbox.batch-size=5"})
@Import(TestcontainersConfig.class)
class OutboxRelayIT {

    @LocalServerPort int port;
    @Autowired JsonMapper json;
    @Autowired JdbcTemplate jdbc;
    @Autowired OutboxRelay relay;
    @Autowired HoldRepository holds;
    @Autowired ConsumerFactory<String, String> consumers;
    // Raw type: Boot registers the bean as KafkaTemplate<?, ?>, and spy matching is strict about generics.
    @SuppressWarnings("rawtypes") @MockitoSpyBean KafkaTemplate kafka;
    @Autowired AdmissionTokens tokens;
    InventoryApi api;
    String eventId;

    @BeforeEach
    void setUp() {
        api = new InventoryApi(port, json, tokens);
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
        Instant expiresAt = holds.findById(orderRef).orElseThrow().getExpiresAt();

        relay.relayAll();
        assertThat(sentAt()).isNotNull();

        try (var consumer = consumers.createConsumer("test-" + UUID.randomUUID(), null)) {
            consumer.subscribe(List.of(Topics.SEAT_EVENTS));
            ConsumerRecord<String, String> found = null;
            long deadline = System.currentTimeMillis() + 10_000;
            while (found == null && System.currentTimeMillis() < deadline) {
                for (var rec : consumer.poll(Duration.ofMillis(500))) {
                    if (rec.value().contains(orderRef)) found = rec;
                }
            }
            assertThat(found).as("SeatHeld for %s on %s", orderRef, Topics.SEAT_EVENTS).isNotNull();
            assertThat(found.key()).isEqualTo(eventId);
            assertThat(found.headers().lastHeader("eventType")).as("eventType header").isNotNull();
            assertThat(new String(found.headers().lastHeader("eventType").value(), StandardCharsets.UTF_8)).isEqualTo("SeatHeld");
            SeatHeld event = json.readValue(found.value(), SeatHeld.class);
            assertThat(event.orderRef()).isEqualTo(orderRef);
            assertThat(event.eventId()).isEqualTo(eventId);
            assertThat(event.expiresAt()).isEqualTo(expiresAt);
        }
    }

    @Test
    void kafkaFailureLeavesRowUnsent() {
        holdOneSeat();
        relay.relayAll(); // flush rows other tests may have left, so the counts below are only ours
        jdbc.update("UPDATE outbox SET sent_at = NULL WHERE aggregate_id = ?", eventId);

        doReturn(CompletableFuture.failedFuture(new KafkaException("broker down")))
                .when(kafka).send(any(ProducerRecord.class));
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
        relay.relayAll(); // flush leftovers from other tests
        jdbc.update("UPDATE outbox SET sent_at = NULL WHERE aggregate_id = ?", eventId);

        // A missing broker makes send() itself throw after max.block.ms; each extra call would block again.
        doThrow(new KafkaException("no broker")).when(kafka).send(any(ProducerRecord.class));
        clearInvocations(kafka);
        assertThat(relay.relayBatch()).isZero();

        verify(kafka, times(1)).send(any(ProducerRecord.class));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM outbox WHERE aggregate_id = ? AND sent_at IS NULL",
                Integer.class, eventId)).isEqualTo(2);
        reset(kafka);
    }

    /** Regression test for bug 015: a backlog bigger than one batch goes out in one run, without waiting for the next poll. */
    @Test
    void relayAllSendsEveryFullBatch() {
        for (int i = 0; i < 12; i++) { // batch size is 5 in this test
            jdbc.update("INSERT INTO outbox (aggregate_id, event_type, payload, created_at) VALUES (?, 'SeatHeld', '{}', NOW(3))", eventId);
        }

        relay.relayAll();

        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM outbox WHERE aggregate_id = ? AND sent_at IS NULL",
                Integer.class, eventId)).isZero();
    }

    /** Regression test for bug 010: the relay's read must not lock the gap where new outbox rows go. */
    @Test
    void slowKafkaDoesNotBlockNewHolds() throws Exception {
        List<String> seats = api.seed(eventId, 2);
        api.hold(eventId, seats.get(0), "user-1", eventId + "-k1");
        doReturn(new CompletableFuture<>()).when(kafka).send(any(ProducerRecord.class)); // never confirmed
        clearInvocations(kafka);

        var relaying = CompletableFuture.supplyAsync(relay::relayBatch);
        verify(kafka, timeout(5000).atLeastOnce()).send(any(ProducerRecord.class)); // rows are locked now
        var hold = api.hold(eventId, seats.get(1), "user-2", eventId + "-k2");

        assertThat(hold.statusCode()).as(hold.body()).isEqualTo(200);
        assertThat(relaying).as("hold finished while the relay was still waiting").isNotDone();
        relaying.get();
        reset(kafka);
    }

    /** Regression test for bug 010: one shared 2s wait per batch, not 2s per row. */
    @Test
    void unconfirmedBatchWaitsOnce() {
        List<String> seats = api.seed(eventId, 4);
        for (int i = 0; i < 4; i++) api.hold(eventId, seats.get(i), "user-1", eventId + "-k" + i);
        doReturn(new CompletableFuture<>()).when(kafka).send(any(ProducerRecord.class));

        long start = System.nanoTime();
        assertThat(relay.relayBatch()).isZero();

        assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(5)); // 4 x 2s = 8s before
        reset(kafka);
    }
}
