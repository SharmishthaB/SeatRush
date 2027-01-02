package dev.seatrush.inventory;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.reset;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

/** The numbers Prometheus reads. The scheduled run is off after startup, so tests decide when the reconciler runs. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "seatrush.sweep-ms=3600000",
        "management.prometheus.metrics.export.enabled=true"}) // Spring Boot may turn export off in tests
@Import(TestcontainersConfig.class)
class MetricsIT {

    private static final String RUNS = "seatrush_reconciler_run_seconds_count";

    @LocalServerPort int port;
    @Autowired Reconciler reconciler;
    @MockitoSpyBean RedisInventory inventory;
    @Autowired SeatRepository seats;
    @Autowired StringRedisTemplate redis;
    @Autowired JdbcTemplate jdbc;
    private final HttpClient http = HttpClient.newHttpClient();

    /** The run at startup happens in the background; wait for it, so it can't change a count during a test. */
    @BeforeEach
    void waitForTheFirstRun() throws Exception {
        Instant deadline = Instant.now().plus(Duration.ofSeconds(10));
        while (get("prometheus").statusCode() == 200 && value(RUNS) < 1) {
            assertThat(Instant.now()).as("no run within 10s").isBefore(deadline);
            Thread.sleep(100);
        }
    }

    private HttpResponse<String> get(String page) throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/actuator/" + page)).build(),
                HttpResponse.BodyHandlers.ofString());
    }

    /** The number on the line that starts with this name and labels. */
    private double value(String metric) throws Exception {
        return get("prometheus").body().lines()
                .filter(line -> line.startsWith(metric + " ") || line.startsWith(metric + "{"))
                .mapToDouble(line -> Double.parseDouble(line.substring(line.lastIndexOf(' ') + 1)))
                .findFirst().orElseThrow(() -> new AssertionError(metric + " is not on the page"));
    }

    private void loseASale() {
        String eventId = UUID.randomUUID().toString();
        String seatId = UUID.randomUUID().toString();
        seats.save(new Seat(seatId, eventId, "S1"));
        inventory.addSeats(eventId, List.of(seatId));
        jdbc.update("UPDATE seat SET sold_order_ref = 'some-order' WHERE id = ?", seatId);
        redis.delete("hold:{" + eventId + "}:" + seatId);
    }

    @Test
    void pageShowsReconcilerAndOutbox() throws Exception {
        reconciler.run();

        assertThat(get("prometheus").statusCode()).isEqualTo(200);
        for (String kind : List.of("stranded", "sale_missing", "hold_missing", "seat_not_listed", "hold_conflict", "sold_only_in_redis")) {
            assertThat(value("seatrush_drift_found{kind=\"" + kind + "\"}")).as(kind).isZero();
        }
        assertThat(value(RUNS)).isGreaterThanOrEqualTo(2);
        assertThat(value("seatrush_outbox_unsent")).isZero();
    }

    /** "Found" goes back to 0 once it is fixed; "repaired" still shows that something happened. */
    @Test
    void repairIsCounted() throws Exception {
        double before = value("seatrush_drift_repaired_total{kind=\"sale_missing\"}");
        loseASale();

        reconciler.run();
        assertThat(value("seatrush_drift_found{kind=\"sale_missing\"}")).isEqualTo(1);

        reconciler.run();
        assertThat(value("seatrush_drift_found{kind=\"sale_missing\"}")).isZero();
        assertThat(value("seatrush_drift_repaired_total{kind=\"sale_missing\"}")).isEqualTo(before + 1);
    }

    /** Otherwise an old "0 drift" would look like a new one. */
    @Test
    void failedRunIsNotCounted() throws Exception {
        double before = value(RUNS);
        loseASale();
        doThrow(new IllegalStateException("Redis died")).when(inventory).restore(any());

        assertThatThrownBy(() -> reconciler.run()).hasMessage("Redis died");
        assertThat(value(RUNS)).isEqualTo(before);

        reset(inventory);
        reconciler.run(); // repairs the seat, so it can't affect another test
        assertThat(value(RUNS)).isEqualTo(before + 1);
    }

    /** They can show settings and memory, which may contain passwords. */
    @ParameterizedTest
    @ValueSource(strings = {"env", "heapdump"})
    void otherActuatorPagesAreHidden(String page) throws Exception {
        assertThat(get("health").statusCode()).isEqualTo(200);
        assertThat(get(page).statusCode()).isEqualTo(404);
    }
}
