package dev.seatrush.inventory;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import java.util.function.BooleanSupplier;

import org.apache.kafka.clients.producer.ProducerRecord;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

import dev.seatrush.admission.AdmissionTokens;
import dev.seatrush.common.events.ConfirmSeat;
import dev.seatrush.common.events.ReleaseSeat;
import dev.seatrush.common.events.SeatEvent;
import dev.seatrush.common.messaging.Topics;
import tools.jackson.databind.json.JsonMapper;

/** Selling a held seat: Redis says who holds it, MySQL makes the final decision. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "seatrush.rate-limit.per-user=1000") // some tests ask every 100ms until a seat is free
@Import(TestcontainersConfig.class)
class SeatSaleIT {

    @LocalServerPort int port;
    @Autowired JsonMapper json;
    @Autowired JdbcTemplate jdbc;
    @Autowired StringRedisTemplate redis;
    @Autowired KafkaTemplate<String, String> kafka;
    @Autowired SeatSaleService sales;
    @MockitoSpyBean SaleStore store; // real by default; one test makes it fail
    @Autowired AdmissionTokens tokens;
    InventoryApi api;
    String eventId;
    String seatId;
    String orderRef;

    /** Every test starts with one seat, held by alice. */
    @BeforeEach
    void holdOneSeat() {
        api = new InventoryApi(port, json, tokens);
        eventId = UUID.randomUUID().toString();
        seatId = api.seed(eventId, 1).getFirst();
        orderRef = api.body(api.hold(eventId, seatId, "alice", eventId + "-k1")).get("orderRef").asString();
    }

    private ConfirmSeat confirmCommand() {
        return new ConfirmSeat(eventId, seatId, orderRef, "alice", Instant.now());
    }

    private String owner() {
        return jdbc.queryForObject("SELECT sold_order_ref FROM seat WHERE id = ?", String.class, seatId);
    }

    private int outboxRows(String type) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM outbox WHERE aggregate_id = ? AND event_type = ?",
                Integer.class, eventId, type);
    }

    /** What an expired hold, or a Redis that lost its data, looks like. */
    private void loseRedisHold() {
        assertThat(redis.delete("hold:{" + eventId + "}:" + seatId)).isTrue();
    }

    private void sendToKafka(SeatEvent command) {
        var message = new ProducerRecord<>(Topics.SEAT_COMMANDS, eventId, json.writeValueAsString(command));
        message.headers().add("eventType", command.getClass().getSimpleName().getBytes(StandardCharsets.UTF_8));
        kafka.send(message).join();
    }

    private static void waitUntil(BooleanSupplier condition) throws InterruptedException {
        Instant deadline = Instant.now().plus(Duration.ofSeconds(10));
        while (!condition.getAsBoolean()) {
            assertThat(Instant.now()).as("condition not met within 10s").isBefore(deadline);
            Thread.sleep(100);
        }
    }

    @Test
    void confirmSellsSeat() {
        sales.confirm(confirmCommand());

        assertThat(owner()).isEqualTo(orderRef);
        assertThat(outboxRows("SeatSold")).isEqualTo(1);
        assertThat(outboxRows("SeatRejected")).isZero();
        assertThat(api.stats(eventId).get("sold").asInt()).isEqualTo(1);
    }

    @Test
    void expiredHoldIsRejected() {
        loseRedisHold();

        sales.confirm(confirmCommand());

        assertThat(owner()).isNull();
        assertThat(outboxRows("SeatRejected")).isEqualTo(1);
        assertThat(outboxRows("SeatSold")).isZero();
    }

    @Test
    void duplicateConfirmSendsNothing() {
        sales.confirm(confirmCommand());
        sales.confirm(confirmCommand());

        assertThat(outboxRows("SeatSold")).isEqualTo(1);
        assertThat(outboxRows("SeatRejected")).isZero();
    }

    /** A rejection here would cancel the payment of a buyer who already owns the seat. */
    @Test
    void duplicateConfirmAfterRedisLossSendsNothing() {
        sales.confirm(confirmCommand());
        loseRedisHold();

        sales.confirm(confirmCommand());

        assertThat(outboxRows("SeatRejected")).isZero();
        assertThat(owner()).isEqualTo(orderRef);
    }

    /** The final guard: Redis forgot the sale and let alice hold a seat that someone else already bought. */
    @Test
    void seatSoldToSomeoneElseIsRejected() {
        jdbc.update("UPDATE seat SET sold_order_ref = 'other-order' WHERE id = ?", seatId);

        sales.confirm(confirmCommand());

        assertThat(owner()).isEqualTo("other-order");
        assertThat(outboxRows("SeatRejected")).isEqualTo(1);
        assertThat(outboxRows("SeatSold")).isZero();
    }

    @Test
    void failedSaveCanBeRetried() {
        doThrow(new DataAccessResourceFailureException("MySQL down")).doCallRealMethod().when(store).sell(any());

        assertThatThrownBy(() -> sales.confirm(confirmCommand())).isInstanceOf(DataAccessResourceFailureException.class);
        assertThat(owner()).isNull();

        sales.confirm(confirmCommand());
        assertThat(owner()).isEqualTo(orderRef);
        assertThat(outboxRows("SeatSold")).isEqualTo(1);
    }

    @Test
    void commandFromKafkaSellsSeat() throws Exception {
        sendToKafka(confirmCommand());
        waitUntil(() -> orderRef.equals(owner()));
    }

    @Test
    void releaseCommandFreesSeat() throws Exception {
        assertThat(api.hold(eventId, seatId, "bob", eventId + "-k2").statusCode()).isEqualTo(409);

        sendToKafka(new ReleaseSeat(eventId, seatId, orderRef, "alice", Instant.now()));

        waitUntil(() -> api.hold(eventId, seatId, "bob", eventId + "-k2").statusCode() == 200);
    }

    /** Alice's hold row used to stay active until its 5 minutes were over, which looked like a double hold (bug 016). */
    @Test
    void releasedHoldIsNoLongerActive() throws Exception {
        sendToKafka(new ReleaseSeat(eventId, seatId, orderRef, "alice", Instant.now()));
        waitUntil(() -> api.hold(eventId, seatId, "bob", eventId + "-k2").statusCode() == 200);

        assertThat(api.stats(eventId).get("doubleHeld").asInt()).isZero();
        assertThat(jdbc.queryForObject("SELECT expires_at <= NOW(3) FROM hold WHERE order_ref = ?", Boolean.class, orderRef)).isTrue();
    }
}
