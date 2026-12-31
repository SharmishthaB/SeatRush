package dev.seatrush.waitingroom;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = "seatrush.rate-limit.per-ip=3")
@Import(TestcontainersConfig.class)
class QueueRateLimitIT {

    @LocalServerPort
    int port;

    @Test
    void newNameOrFakeAddressDoesNotAvoidTheLimit() {
        QueueApi api = new QueueApi(port);
        for (int i = 0; i < 3; i++) assertThat(api.join("event", "user-" + i).statusCode()).isEqualTo(200);

        var res = api.send("POST", "event", "join", "X-User-Id", "user-new", "X-Forwarded-For", "203.0.113.7");
        assertThat(res.statusCode()).isEqualTo(429);
        assertThat(res.body()).contains("RATE_LIMITED");
    }
}
