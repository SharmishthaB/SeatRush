package dev.seatrush.inventory;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mockingDetails;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.testcontainers.containers.GenericContainer;

import dev.seatrush.admission.AdmissionTokens;
import tools.jackson.databind.json.JsonMapper;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(TestcontainersConfig.class)
class HoldApiIT {

    @LocalServerPort int port;
    @Autowired JsonMapper json;
    @Autowired JdbcTemplate jdbc;
    @Autowired RedisInventory redis;
    @Autowired @Qualifier("redis") GenericContainer<?> redisContainer;
    @MockitoSpyBean HoldStore store; // real by default; one test makes it fail
    @MockitoSpyBean HoldRepository holds; // real by default; one test hides a saved row
    @Autowired AdmissionTokens tokens;
    InventoryApi api;
    String eventId;

    @BeforeEach
    void setUp() {
        api = new InventoryApi(port, json, tokens);
        eventId = UUID.randomUUID().toString(); // fresh event per test = no shared state
    }

    /** Idempotency keys are global, so each test makes its own unique ones. */
    private String key(String name) {
        return eventId + "-" + name;
    }

    private int outboxRows() {
        return jdbc.queryForObject("SELECT COUNT(*) FROM outbox WHERE aggregate_id = ?", Integer.class, eventId);
    }

    @Test
    void holdReturnsOrderRefAndWritesOutboxRow() {
        String seatId = api.seed(eventId, 1).getFirst();

        var res = api.hold(eventId, seatId, "user-1", key("k1"));

        assertThat(res.statusCode()).as(res.body()).isEqualTo(200);
        var body = api.body(res);
        assertThat(body.get("status").asString()).isEqualTo("HELD");
        assertThat(body.get("seatId").asString()).isEqualTo(seatId);
        String payload = jdbc.queryForObject("SELECT payload FROM outbox WHERE aggregate_id = ?", String.class, eventId);
        assertThat(json.readTree(payload).get("orderRef").asString()).isEqualTo(body.get("orderRef").asString());
        assertThat(api.stats(eventId).get("held").asInt()).isEqualTo(1);
    }

    /** Hibernate writes UTC, so MySQL's own clock (NOW) can be compared with it, whatever time zone this machine uses. */
    @Test
    void expiryIsComparableWithMySqlClock() {
        String seatId = api.seed(eventId, 1).getFirst();
        api.hold(eventId, seatId, "user-1", key("k1"));

        Integer secondsLeft = jdbc.queryForObject(
                "SELECT TIMESTAMPDIFF(SECOND, NOW(3), expires_at) FROM hold WHERE event_id = ?", Integer.class, eventId);
        assertThat(secondsLeft).isBetween(270, 300);
    }

    @Test
    void retrySameKeyReturnsSameHold() {
        String seatId = api.seed(eventId, 1).getFirst();
        var first = api.hold(eventId, seatId, "user-1", key("k1"));
        var retry = api.hold(eventId, seatId, "user-1", key("k1"));

        assertThat(retry.statusCode()).isEqualTo(200);
        assertThat(api.body(retry)).isEqualTo(api.body(first));
        assertThat(outboxRows()).isEqualTo(1);
    }

    @Test
    void concurrentRetrySameKeyReturnsSameHold() throws Exception {
        String seatId = api.seed(eventId, 1).getFirst();
        List<Future<HttpResponse<String>>> calls = new ArrayList<>();
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int i = 0; i < 10; i++) calls.add(pool.submit(() -> api.hold(eventId, seatId, "user-1", key("k1"))));
        }

        List<String> orderRefs = new ArrayList<>();
        for (var call : calls) {
            var res = call.get();
            if (res.statusCode() == 200) orderRefs.add(api.body(res).get("orderRef").asString());
            else {
                assertThat(res.statusCode()).as(res.body()).isEqualTo(409);
                assertThat(api.body(res).get("error").asString()).isEqualTo("IN_PROGRESS");
            }
        }
        assertThat(orderRefs).isNotEmpty();
        assertThat(orderRefs).containsOnly(orderRefs.getFirst());
        assertThat(api.stats(eventId).get("holdRows").asInt()).isEqualTo(1);
        assertThat(outboxRows()).isEqualTo(1);
    }

    @Test
    void sameKeyTwoUsersConcurrentlyNeverSharesHold() throws Exception {
        for (int round = 0; round < 10; round++) { // repeat to make the race likely
            List<String> seats = api.seed(eventId, 2);
            String sharedKey = key("shared-" + round);
            Future<HttpResponse<String>> a, b;
            try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
                a = pool.submit(() -> api.hold(eventId, seats.get(0), "alice-" + UUID.randomUUID(), sharedKey));
                b = pool.submit(() -> api.hold(eventId, seats.get(1), "bob-" + UUID.randomUUID(), sharedKey));
            }
            var statuses = List.of(a.get().statusCode(), b.get().statusCode());
            assertThat(statuses).containsExactlyInAnyOrder(200, 422);

            // The loser's seat must be free again in Redis, not stuck for 5 minutes.
            String loserSeat = a.get().statusCode() == 422 ? seats.get(0) : seats.get(1);
            var other = api.hold(eventId, loserSeat, "carol-" + UUID.randomUUID(), key("carol-" + round));
            assertThat(other.statusCode()).as(other.body()).isEqualTo(200);
        }
    }

    @Test
    void keyRacePastLookupReleasesLoserAndReturns422() {
        List<String> seats = api.seed(eventId, 2);
        api.hold(eventId, seats.get(0), "alice", key("k1"));
        // Simulate bob's lookup running before alice's commit: the first lookup misses, later ones are real.
        // Repositories are interfaces, so "real method" means the spy's default answer (delegate to the real bean).
        var real = mockingDetails(holds).getMockCreationSettings().getDefaultAnswer();
        doReturn(Optional.empty()).doAnswer(real).when(holds).findByIdempotencyKey(anyString());

        var bob = api.hold(eventId, seats.get(1), "bob", key("k1"));

        assertThat(bob.statusCode()).as(bob.body()).isEqualTo(422);
        assertThat(api.hold(eventId, seats.get(1), "carol", key("k2")).statusCode()).isEqualTo(200);
    }

    @Test
    void invalidHeadersReturn400WithoutClaiming() {
        String seatId = api.seed(eventId, 1).getFirst();
        assertThat(api.hold(eventId, seatId, "user-1", "k".repeat(65)).statusCode()).isEqualTo(400);
        assertThat(api.hold(eventId, seatId, " ", key("k1")).statusCode()).isEqualTo(400);
        assertThat(redis.countHolds(eventId)).isZero();
    }

    @Test
    void retryAfterExpiryReportsExpired() {
        String seatId = api.seed(eventId, 1).getFirst();
        api.hold(eventId, seatId, "user-1", key("k1"));
        // Time computed in SQL: a java.sql.Timestamp would be shifted by the JVM's time zone.
        jdbc.update("UPDATE hold SET expires_at = UTC_TIMESTAMP(3) - INTERVAL 1 HOUR WHERE idempotency_key = ?", key("k1"));

        var retry = api.hold(eventId, seatId, "user-1", key("k1"));

        assertThat(retry.statusCode()).isEqualTo(200);
        assertThat(api.body(retry).get("status").asString()).isEqualTo("EXPIRED");
    }

    @Test
    void reusedKeyDifferentSeatReturns422() {
        List<String> seats = api.seed(eventId, 2);
        api.hold(eventId, seats.get(0), "user-1", key("k1"));

        var res = api.hold(eventId, seats.get(1), "user-1", key("k1"));

        assertThat(res.statusCode()).isEqualTo(422);
    }

    @Test
    void takenSeatReturns409() {
        String seatId = api.seed(eventId, 1).getFirst();
        api.hold(eventId, seatId, "user-1", key("k1"));

        var res = api.hold(eventId, seatId, "user-2", key("k2"));

        assertThat(res.statusCode()).isEqualTo(409);
        assertThat(api.body(res).get("error").asString()).isEqualTo("TAKEN");
    }

    /** Regression test for bug 021: most buyers in a rush want a taken seat, so they must not queue for a MySQL connection. */
    @Test
    void takenSeatIsRefusedWithoutAskingMySql() {
        String seatId = api.seed(eventId, 1).getFirst();
        api.hold(eventId, seatId, "user-1", key("k1"));

        assertThat(api.hold(eventId, seatId, "user-2", key("k2")).statusCode()).isEqualTo(409);

        verify(holds, never()).findByIdempotencyKey(key("k2"));
    }

    @Test
    void retryAfterSomeoneElseTookTheSeatIsTaken() {
        String seatId = api.seed(eventId, 1).getFirst();
        String orderRef = api.body(api.hold(eventId, seatId, "user-1", key("k1"))).get("orderRef").asString();
        redis.release(eventId, seatId, "user-1", orderRef); // as if the hold had expired
        api.hold(eventId, seatId, "user-2", key("k2"));

        var retry = api.hold(eventId, seatId, "user-1", key("k1"));

        assertThat(retry.statusCode()).isEqualTo(409);
        assertThat(api.body(retry).get("error").asString()).isEqualTo("TAKEN");
    }

    @Test
    void fifthSeatReturns409LimitExceeded() {
        List<String> seats = api.seed(eventId, 5);
        for (int i = 0; i < 4; i++) {
            assertThat(api.hold(eventId, seats.get(i), "user-1", key("k" + i)).statusCode()).isEqualTo(200);
        }

        var res = api.hold(eventId, seats.get(4), "user-1", key("k4"));

        assertThat(res.statusCode()).isEqualTo(409);
        assertThat(api.body(res).get("error").asString()).isEqualTo("LIMIT_EXCEEDED");
    }

    @Test
    void unknownSeatReturns404() {
        api.seed(eventId, 1);
        assertThat(api.hold(eventId, "no-such-seat", "user-1", key("k1")).statusCode()).isEqualTo(404);
    }

    @Test
    void missingHeadersReturn400() {
        String seatId = api.seed(eventId, 1).getFirst();
        assertThat(api.hold(eventId, seatId, null, key("k1")).statusCode()).isEqualTo(400);
        assertThat(api.hold(eventId, seatId, "user-1", null).statusCode()).isEqualTo(400);
    }

    @Test
    void mysqlFailureReleasesRedisHold() {
        String seatId = api.seed(eventId, 1).getFirst();
        doThrow(new CannotCreateTransactionException("simulated: no DB connection")).when(store).save(any());

        var failed = api.hold(eventId, seatId, "user-1", key("k1"));
        assertThat(failed.statusCode()).isEqualTo(503);
        assertThat(redis.countHolds(eventId)).isZero();
    }

    /** Regression test for bug 012: user "a" + key "b:..." must not equal user "a:b" + key "...". */
    @Test
    void colonInUserIdNeverSharesOrderRef() {
        List<String> seats = api.seed(eventId, 2);
        var first = api.hold(eventId, seats.get(0), "a", "b:" + eventId);
        var second = api.hold(eventId, seats.get(1), "a:b", eventId);

        assertThat(second.statusCode()).as(second.body()).isEqualTo(200);
        assertThat(api.body(second).get("orderRef")).isNotEqualTo(api.body(first).get("orderRef"));
    }

    /** Regression test for bug 014. */
    @Test
    void keysDifferingOnlyInCaseAreDifferentKeys() {
        List<String> seats = api.seed(eventId, 2);
        assertThat(api.hold(eventId, seats.get(0), "user-1", key("KEY")).statusCode()).isEqualTo(200);
        assertThat(api.hold(eventId, seats.get(1), "user-2", key("key")).statusCode()).isEqualTo(200);
    }

    /** Regression test for bug 009: MySQL committed, but the reply got lost, so the save looks failed. */
    @Test
    void lostCommitReplyNeverDoubleHolds() {
        String seatId = api.seed(eventId, 1).getFirst();
        doAnswer(call -> {
            call.callRealMethod();
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    throw new DataAccessResourceFailureException("simulated: connection lost after commit");
                }
            });
            return null;
        }).doCallRealMethod().when(store).save(any());

        assertThat(api.hold(eventId, seatId, "user-1", key("k1")).statusCode()).isEqualTo(503);

        assertThat(api.hold(eventId, seatId, "user-2", key("k2")).statusCode()).isEqualTo(409);
        assertThat(api.hold(eventId, seatId, "user-1", key("k1")).statusCode()).isEqualTo(200); // the retry finds the saved hold
        assertThat(api.stats(eventId).get("holdRows").asInt()).isEqualTo(1);
    }

    /** Regression test for bug 011: a Redis that accepts connections but never answers. */
    @Test
    void frozenRedisReturns503Quickly() {
        String seatId = api.seed(eventId, 1).getFirst();
        var docker = redisContainer.getDockerClient();
        docker.pauseContainerCmd(redisContainer.getContainerId()).exec();
        try {
            long start = System.nanoTime();
            var res = api.hold(eventId, seatId, "user-1", key("k1"));
            assertThat(res.statusCode()).as(res.body()).isEqualTo(503);
            assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(10));
        } finally {
            docker.unpauseContainerCmd(redisContainer.getContainerId()).exec();
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"none", "broken", "expired", "other user", "other event"})
    void badTokenIs403AndTouchesNothing(String kind) {
        String seatId = api.seed(eventId, 1).getFirst();
        Instant later = Instant.now().plusSeconds(60);
        String token = switch (kind) {
            case "none" -> null;
            case "broken" -> "not.a.real.token";
            case "expired" -> tokens.issue(eventId, "user-1", Instant.now().minusSeconds(1));
            case "other user" -> tokens.issue(eventId, "user-2", later);
            default -> tokens.issue("other-event", "user-1", later);
        };

        var res = api.holdWithToken(eventId, seatId, "user-1", key("k1"), token);

        assertThat(res.statusCode()).as(res.body()).isEqualTo(403);
        assertThat(res.body()).contains("ADMISSION_REQUIRED");
        verify(holds, never()).findByIdempotencyKey(anyString());
        assertThat(api.hold(eventId, seatId, "user-2", key("k2")).statusCode()).isEqualTo(200); // the seat is still free
    }

    /** Redis can't answer here, so a 403 proves that the token is checked first. */
    @Test
    void badTokenIs403EvenWhenRedisIsFrozen() {
        String seatId = api.seed(eventId, 1).getFirst();
        var docker = redisContainer.getDockerClient();
        docker.pauseContainerCmd(redisContainer.getContainerId()).exec();
        try {
            assertThat(api.holdWithToken(eventId, seatId, "user-1", key("k1"), null).statusCode()).isEqualTo(403);
        } finally {
            docker.unpauseContainerCmd(redisContainer.getContainerId()).exec();
        }
    }

    @Test
    void eleventhHoldInTenSecondsIs429() {
        String seatId = api.seed(eventId, 1).getFirst();
        for (int i = 0; i < 10; i++) {
            assertThat(api.hold(eventId, seatId, "user-1", key("k1")).statusCode()).isEqualTo(200);
        }

        var res = api.hold(eventId, seatId, "user-1", key("k1"));
        assertThat(res.statusCode()).isEqualTo(429);
        assertThat(res.body()).contains("RATE_LIMITED");
        assertThat(api.hold(eventId, seatId, "user-2", key("k2")).statusCode()).isEqualTo(409);
    }
}
