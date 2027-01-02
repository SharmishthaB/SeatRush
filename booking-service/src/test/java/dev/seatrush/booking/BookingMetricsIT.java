package dev.seatrush.booking;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Instant;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;

import dev.seatrush.common.events.SeatHeld;

/** The numbers Prometheus reads. The payment worker is off (1h interval), so the order stays where it is. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "seatrush.worker.poll-ms=3600000",
        "management.prometheus.metrics.export.enabled=true"}) // Spring Boot may turn export off in tests
@Import(TestcontainersConfig.class)
class BookingMetricsIT {

    @LocalServerPort int port;
    @Autowired OrderStore store;
    private final HttpClient http = HttpClient.newHttpClient();

    private HttpResponse<String> get(String page) throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/actuator/" + page)).build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private double orders(String status) throws Exception {
        String line = "seatrush_orders{status=\"" + status + "\"} ";
        return get("prometheus").body().lines().filter(l -> l.startsWith(line))
                .mapToDouble(l -> Double.parseDouble(l.substring(line.length())))
                .findFirst().orElseThrow(() -> new AssertionError(line + "is not on the page"));
    }

    @Test
    void ordersAreCountedByStatus() throws Exception {
        for (String status : new String[] {"CONFIRMING", "CAPTURING", "CANCELLING", "CAPTURE_FAILED"}) {
            assertThat(orders(status)).as(status).isZero();
        }
        double before = orders("AUTHORIZING");

        Instant now = Instant.now();
        store.create(new SeatHeld("event-1", "seat-1", UUID.randomUUID().toString(), "alice", now, now.plusSeconds(300)));

        assertThat(orders("AUTHORIZING")).isEqualTo(before + 1);
    }

    @Test
    void otherActuatorPagesAreHidden() throws Exception {
        assertThat(get("health").statusCode()).isEqualTo(200);
        assertThat(get("env").statusCode()).isEqualTo(404);
    }
}
