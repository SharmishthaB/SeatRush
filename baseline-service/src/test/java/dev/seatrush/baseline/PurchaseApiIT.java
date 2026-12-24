package dev.seatrush.baseline;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;

import tools.jackson.databind.json.JsonMapper;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(TestcontainersConfig.class)
class PurchaseApiIT {

    @LocalServerPort int port;
    @Autowired JsonMapper json;
    BaselineApi api;
    String eventId;

    @BeforeEach
    void setUp() {
        api = new BaselineApi(port, json);
        eventId = UUID.randomUUID().toString(); // fresh event per test = no shared state
    }

    /** Idempotency keys are global, so each test makes its own unique ones. */
    private String key(String name) {
        return eventId + "-" + name;
    }

    @Test
    void retrySameKeyReturnsSameResult() {
        String seatId = api.seed(eventId, 1).getFirst();

        var first = api.purchase(eventId, seatId, "user-1", key("key-1"));
        var retry = api.purchase(eventId, seatId, "user-1", key("key-1")); // e.g. client timed out and retried

        assertThat(first.statusCode()).isEqualTo(200);
        assertThat(retry.statusCode()).isEqualTo(200);
        assertThat(api.body(retry)).isEqualTo(api.body(first));
        assertThat(api.stats(eventId).get("sold").asInt()).isEqualTo(1);
    }

    @Test
    void secondBuyerOfSameSeatGetsSeatTaken() {
        String seatId = api.seed(eventId, 1).getFirst();
        var first = api.purchase(eventId, seatId, "user-1", key("key-1"));
        assertThat(first.statusCode()).as(first.body()).isEqualTo(200);

        var second = api.purchase(eventId, seatId, "user-2", key("key-2"));

        assertThat(second.statusCode()).isEqualTo(409);
        assertThat(api.body(second).get("error").asString()).isEqualTo("SEAT_TAKEN");
    }

    /** Regression test for bug 004: a reused key with different request details must be rejected, not answered. */
    @Test
    void reusedKeyWithDifferentRequestReturns422() {
        List<String> seatIds = api.seed(eventId, 2);
        api.purchase(eventId, seatIds.get(0), "user-1", key("key-1"));

        var otherSeat = api.purchase(eventId, seatIds.get(1), "user-1", key("key-1"));
        var otherUser = api.purchase(eventId, seatIds.get(0), "user-2", key("key-1"));

        assertThat(otherSeat.statusCode()).isEqualTo(422);
        assertThat(api.body(otherSeat).get("error").asString()).isEqualTo("IDEMPOTENCY_KEY_REUSED");
        assertThat(otherUser.statusCode()).isEqualTo(422);
        assertThat(api.stats(eventId).get("sold").asInt()).isEqualTo(1);
    }

    @Test
    void unknownSeatReturns404() {
        var response = api.purchase(eventId, "no-such-seat", "user-1", key("key-1"));

        assertThat(response.statusCode()).isEqualTo(404);
    }

    @Test
    void missingHeadersReturn400() {
        String seatId = api.seed(eventId, 1).getFirst();

        assertThat(api.purchase(eventId, seatId, "user-1", null).statusCode()).isEqualTo(400);
        assertThat(api.purchase(eventId, seatId, null, key("key-1")).statusCode()).isEqualTo(400);
    }

    /** Regression test for bug 013. */
    @Test
    void tooLongHeadersReturn400() {
        String seatId = api.seed(eventId, 1).getFirst();

        assertThat(api.purchase(eventId, seatId, "user-1", "k".repeat(65)).statusCode()).isEqualTo(400);
        assertThat(api.purchase(eventId, seatId, "u".repeat(65), key("key-1")).statusCode()).isEqualTo(400);
    }

    /** Regression test for bug 014: "Alice" and "alice" are two users, each with their own 4-seat limit. */
    @Test
    void userIdsDifferingOnlyInCaseHaveSeparateLimits() {
        List<String> seatIds = api.seed(eventId, 5);
        for (int i = 0; i < 4; i++) {
            assertThat(api.purchase(eventId, seatIds.get(i), "Alice", key("key-" + i)).statusCode()).isEqualTo(200);
        }

        assertThat(api.purchase(eventId, seatIds.get(4), "alice", key("key-4")).statusCode()).isEqualTo(200);
    }
}
