package dev.seatrush.baseline;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.http.HttpResponse;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.Semaphore;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.IntFunction;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;

import tools.jackson.databind.json.JsonMapper;

/** The core claim: under concurrent load, no seat is ever sold twice and the per-user limit holds. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(TestcontainersConfig.class)
class PurchaseConcurrencyIT {

    @LocalServerPort int port;
    @Autowired JsonMapper json;
    BaselineApi api;
    String eventId;

    @BeforeEach
    void setUp() {
        api = new BaselineApi(port, json);
        eventId = UUID.randomUUID().toString();
    }

    @Test
    void thousandBuyersHundredSeatsZeroOversell() throws Exception {
        List<String> seats = api.seed(eventId, 100);

        List<HttpResponse<String>> responses = runConcurrently(1000, i -> api.purchase(
                eventId,
                seats.get(ThreadLocalRandom.current().nextInt(seats.size())),
                "user-" + i,
                eventId + "-key-" + i));

        var stats = api.stats(eventId);
        long successes = responses.stream().filter(r -> r.statusCode() == 200).count();
        assertThat(stats.get("oversold").asInt()).isZero();
        assertThat(stats.get("sold").asInt()).isLessThanOrEqualTo(100);
        assertThat(successes).isEqualTo(stats.get("sold").asInt());
        // 503 = connection pool exhausted (fail fast). Anything else, like 500, is a bug.
        assertThat(responses).allSatisfy(r -> assertThat(r.statusCode()).isIn(200, 409, 503));
    }

    @Test
    void perUserLimitHoldsUnderConcurrency() throws Exception {
        List<String> seats = api.seed(eventId, 20);

        List<HttpResponse<String>> responses = runConcurrently(20, i -> api.purchase(
                eventId, seats.get(i), "greedy-user", eventId + "-greedy-" + i));

        long successes = responses.stream().filter(r -> r.statusCode() == 200).count();
        assertThat(successes).isEqualTo(4);
        assertThat(api.stats(eventId).get("sold").asInt()).isEqualTo(4);
    }

    /**
     * At most this many HTTP requests in flight. 1000 simultaneous TCP connects overflow Tomcat's
     * accept queue (accept-count, default 100) and Windows refuses them with ConnectException.
     * We are testing database locking, not TCP accept capacity (see devlog bug 003).
     */
    private static final int MAX_IN_FLIGHT = 200;

    /** Runs n tasks on virtual threads, all released at the same instant by a latch, to maximize contention. */
    private <T> List<T> runConcurrently(int n, IntFunction<T> task) throws InterruptedException, ExecutionException {
        var startGate = new CountDownLatch(1);
        var inFlight = new Semaphore(MAX_IN_FLIGHT);
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<T>> futures = new ArrayList<>();
            for (int i = 0; i < n; i++) {
                int index = i;
                futures.add(executor.submit(() -> {
                    startGate.await();
                    inFlight.acquire();
                    try {
                        return task.apply(index);
                    } finally {
                        inFlight.release();
                    }
                }));
            }
            startGate.countDown();
            List<T> results = new ArrayList<>();
            for (Future<T> future : futures) {
                results.add(future.get());
            }
            return results;
        }
    }
}
