package dev.seatrush.booking;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Instant;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;

import dev.seatrush.common.events.SeatHeld;
import tools.jackson.databind.json.JsonMapper;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = "seatrush.worker.poll-ms=3600000")
@Import(TestcontainersConfig.class)
class BookingApiIT {

    @LocalServerPort int port;
    @Autowired JsonMapper json;
    @Autowired OrderStore store;
    private final HttpClient http = HttpClient.newHttpClient();
    private final String orderRef = UUID.randomUUID().toString();

    @BeforeEach
    void aliceHasAnOrder() {
        store.create(new SeatHeld("event-1", "seat-1", orderRef, "alice", Instant.now(), Instant.now().plusSeconds(300)));
    }

    private HttpResponse<String> get(String orderRef, String userId) throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/bookings/" + orderRef));
        if (userId != null) request.header("X-User-Id", userId);
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    @Test
    void ownerSeesOrder() throws Exception {
        var res = get(orderRef, "alice");
        assertThat(res.statusCode()).as(res.body()).isEqualTo(200);
        assertThat(json.readTree(res.body())).isEqualTo(json.readTree(
                "{\"orderRef\":\"" + orderRef + "\",\"eventId\":\"event-1\",\"seatId\":\"seat-1\",\"status\":\"AUTHORIZING\"}"));
    }

    /** Same answer as an unknown order, so nobody can find out which order numbers exist. */
    @Test
    void otherUsersOrderIs404() throws Exception {
        var res = get(orderRef, "bob");
        assertThat(res.statusCode()).isEqualTo(404);
        assertThat(res.body()).isEqualTo(get(UUID.randomUUID().toString(), "bob").body());
    }

    @Test
    void unknownOrderIs404() throws Exception {
        var res = get(UUID.randomUUID().toString(), "alice");
        assertThat(res.statusCode()).isEqualTo(404);
        assertThat(res.body()).isEqualTo("{\"error\":\"NOT_FOUND\"}");
    }

    @Test
    void missingUserHeaderIs400() throws Exception {
        assertThat(get(orderRef, null).statusCode()).isEqualTo(400);
    }
}
