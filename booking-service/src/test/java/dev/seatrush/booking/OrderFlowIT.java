package dev.seatrush.booking;

import static dev.seatrush.booking.OrderStatus.AUTHORIZING;
import static dev.seatrush.booking.OrderStatus.CANCELLING;
import static dev.seatrush.booking.OrderStatus.CAPTURING;
import static dev.seatrush.booking.OrderStatus.CONFIRMING;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.doThrow;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.BooleanSupplier;

import org.apache.kafka.clients.producer.ProducerRecord;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.ConsumerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

import dev.seatrush.common.events.ConfirmSeat;
import dev.seatrush.common.events.SeatEvent;
import dev.seatrush.common.events.SeatHeld;
import dev.seatrush.common.events.SeatRejected;
import dev.seatrush.common.events.SeatSold;
import dev.seatrush.common.messaging.Topics;
import io.micrometer.core.instrument.MeterRegistry;
import tools.jackson.databind.json.JsonMapper;

/** Real messages through a real Kafka: how orders are created and moved, and what happens to messages that fail. */
// The payment worker is off (1h interval), so only messages move the orders here.
@SpringBootTest(properties = {"seatrush.kafka.retry-ms=2000", "seatrush.worker.poll-ms=3600000"})
@Import(TestcontainersConfig.class)
class OrderFlowIT {

    @Autowired JsonMapper json;
    @Autowired JdbcTemplate jdbc;
    @Autowired KafkaTemplate<String, String> kafka;
    @Autowired ConsumerFactory<String, String> consumers;
    @Autowired OrderRepository orders;
    @MockitoSpyBean OrderStore store; // real by default; two tests make it fail
    @Autowired MeterRegistry metrics;
    private final Instant now = Instant.now().truncatedTo(ChronoUnit.MILLIS);
    private final String eventId = UUID.randomUUID().toString();
    private String orderRef;

    @BeforeEach
    void newOrderRef() {
        orderRef = UUID.randomUUID().toString();
    }

    private SeatHeld held(String orderRef) {
        return new SeatHeld(eventId, "seat-1", orderRef, "alice", now, now.plusSeconds(300));
    }

    private SeatSold sold() {
        return new SeatSold(eventId, "seat-1", orderRef, "alice", now);
    }

    private SeatRejected rejected() {
        return new SeatRejected(eventId, "seat-1", orderRef, "alice", now);
    }

    private ConfirmSeat confirm() {
        return new ConfirmSeat(eventId, "seat-1", orderRef, "alice", now);
    }

    private void send(SeatEvent event) {
        send(event.getClass().getSimpleName(), json.writeValueAsString(event));
    }

    private void send(String type, String body) {
        var message = new ProducerRecord<>(Topics.SEAT_EVENTS, eventId, body);
        message.headers().add("eventType", type.getBytes(StandardCharsets.UTF_8));
        kafka.send(message).join();
    }

    private OrderStatus status(String orderRef) {
        return orders.findById(orderRef).map(BookingOrder::getStatus).orElse(null);
    }

    /** All messages of one concert share a partition, so once this later one is handled, the earlier ones were too. */
    private void waitUntilConsumed() throws InterruptedException {
        String marker = UUID.randomUUID().toString();
        send(held(marker));
        waitUntil(() -> status(marker) != null);
    }

    private static void waitUntil(BooleanSupplier condition) throws InterruptedException {
        Instant deadline = Instant.now().plus(Duration.ofSeconds(20));
        while (!condition.getAsBoolean()) {
            assertThat(Instant.now()).as("condition not met within 20s").isBefore(deadline);
            Thread.sleep(100);
        }
    }

    /** Bodies of this concert's dead-lettered messages. */
    private List<String> deadLetters(int expected) {
        List<String> found = new ArrayList<>();
        try (var consumer = consumers.createConsumer("test-" + UUID.randomUUID(), null)) {
            consumer.subscribe(List.of(Topics.SEAT_EVENTS + "-dlt"));
            // Expecting none still needs a wait long enough to have seen one.
            Instant deadline = Instant.now().plusSeconds(expected == 0 ? 5 : 15);
            while (Instant.now().isBefore(deadline) && (expected == 0 || found.size() < expected)) {
                for (var message : consumer.poll(Duration.ofMillis(300))) {
                    if (eventId.equals(message.key())) found.add(message.value());
                }
            }
        }
        return found;
    }

    /** What the dashboard shows as dead-letter messages. */
    private double deadLettersCounted() {
        var counter = metrics.find("seatrush.dead.letters").tag("topic", Topics.SEAT_EVENTS).counter();
        return counter == null ? 0 : counter.count(); // it exists only after the first one
    }

    /** An order already waiting for inventory's answer. */
    private void orderInConfirming() {
        store.create(held(orderRef));
        assertThat(store.move(orderRef, AUTHORIZING, CONFIRMING)).isTrue();
    }

    @Test
    void heldSeatCreatesOrder() throws Exception {
        send(held(orderRef));
        waitUntilConsumed();

        BookingOrder order = orders.findById(orderRef).orElseThrow();
        assertThat(order.getStatus()).isEqualTo(AUTHORIZING);
        assertThat(order.getUserId()).isEqualTo("alice");
        assertThat(order.getSeatId()).isEqualTo("seat-1");
        assertThat(order.getHoldExpiresAt()).isEqualTo(now.plusSeconds(300));
    }

    @Test
    void duplicateHeldKeepsState() throws Exception {
        orderInConfirming();
        send(held(orderRef));
        waitUntilConsumed();
        assertThat(status(orderRef)).isEqualTo(CONFIRMING);
    }

    @Test
    void soldMovesToCapturing() throws Exception {
        orderInConfirming();
        send(sold());
        waitUntilConsumed();
        assertThat(status(orderRef)).isEqualTo(CAPTURING);
    }

    @Test
    void rejectedMovesToCancelling() throws Exception {
        orderInConfirming();
        send(rejected());
        waitUntilConsumed();
        assertThat(status(orderRef)).isEqualTo(CANCELLING);
    }

    @Test
    void lateRejectionAfterSaleIsIgnored() throws Exception {
        orderInConfirming();
        send(sold());
        send(rejected());
        waitUntilConsumed();
        assertThat(status(orderRef)).isEqualTo(CAPTURING);
    }

    @Test
    void moveWithCommandWritesOutboxOnce() {
        store.create(held(orderRef));

        assertThat(store.move(orderRef, AUTHORIZING, CONFIRMING, confirm())).isTrue();
        assertThat(store.move(orderRef, AUTHORIZING, CONFIRMING, confirm())).isFalse();

        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM outbox WHERE aggregate_id = ? AND event_type = 'ConfirmSeat'",
                Integer.class, eventId)).isEqualTo(1);
    }

    @Test
    void unreadableMessageGoesToDltAndNextIsProcessed() throws Exception {
        String oldHeld = "{\"eventId\":\"" + eventId + "\",\"seatId\":\"s\",\"orderRef\":\"o\",\"userId\":\"u\",\"at\":\"" + now + "\"}";
        double countedBefore = deadLettersCounted();
        send("SeatHeld", "{broken");
        send("SeatHeld", oldHeld); // from before M4: no expiresAt
        send(confirm());           // a command doesn't belong on this topic
        send(held(orderRef));

        waitUntil(() -> status(orderRef) == AUTHORIZING);
        assertThat(deadLetters(3)).containsExactly("{broken", oldHeld, json.writeValueAsString(confirm()));
        assertThat(deadLettersCounted()).isEqualTo(countedBefore + 3);
    }

    @Test
    void temporaryFailureIsRetriedNotDeadLettered() throws Exception {
        doThrow(new DataAccessResourceFailureException("MySQL down")).doCallRealMethod()
                .when(store).create(argThat(e -> e != null && e.orderRef().equals(orderRef)));

        send(held(orderRef));

        waitUntil(() -> status(orderRef) == AUTHORIZING);
        assertThat(deadLetters(0)).isEmpty();
    }

    @Test
    void lastingFailureIsDeadLetteredAndNextIsProcessed() throws Exception {
        doThrow(new DataAccessResourceFailureException("MySQL down"))
                .when(store).create(argThat(e -> e != null && e.orderRef().equals(orderRef)));

        send(held(orderRef));
        waitUntilConsumed();

        assertThat(status(orderRef)).isNull();
        assertThat(deadLetters(1)).containsExactly(json.writeValueAsString(held(orderRef)));
    }
}
