package dev.seatrush.waitingroom;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.testcontainers.containers.GenericContainer;

import dev.seatrush.admission.AdmissionTokens;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(TestcontainersConfig.class)
class QueueApiIT {

    @LocalServerPort
    int port;
    @Autowired
    JsonMapper json;
    @Autowired
    StringRedisTemplate redis;
    @Autowired
    AdmissionTokens tokens;
    @Autowired
    GenericContainer<?> redisContainer;

    private final String eventId = UUID.randomUUID().toString();
    private QueueApi api;

    @BeforeEach
    void setUp() {
        api = new QueueApi(port);
    }

    @Test
    void waitingThenAdmittedWithValidToken() {
        var joined = api.join(eventId, "alice");
        assertThat(joined.statusCode()).as(joined.body()).isEqualTo(200);
        JsonNode waiting = json.readTree(joined.body());
        assertThat(waiting.get("status").asString()).isEqualTo("WAITING");
        assertThat(waiting.get("position").asInt()).isEqualTo(1);
        assertThat(waiting.get("retryAfterSeconds").asInt()).isEqualTo(2);

        redis.opsForHash().increment("queue:{" + eventId + "}", "updatedAt", -1000.0); // one second passes

        JsonNode admitted = json.readTree(api.status(eventId, "alice").body());
        assertThat(admitted.get("status").asString()).isEqualTo("ADMITTED");
        String token = admitted.get("token").asString();
        assertThat(tokens.isValid(token, eventId, "alice")).isTrue();
        long expiresAt = Instant.parse(admitted.get("expiresAt").asString()).toEpochMilli();
        assertThat(token.split("\\.")[2]).isEqualTo(String.valueOf(expiresAt));
    }

    @Test
    void statusWithoutTicketIs404() {
        var res = api.status(eventId, "stranger");
        assertThat(res.statusCode()).isEqualTo(404);
        assertThat(res.body()).contains("NOT_IN_QUEUE");
    }

    @Test
    void missingOrLongUserIs400() {
        assertThat(api.send("POST", eventId, "join").statusCode()).isEqualTo(400);
        assertThat(api.join(eventId, "u".repeat(65)).statusCode()).isEqualTo(400);
        assertThat(api.join(eventId, "u".repeat(64)).statusCode()).isEqualTo(200);
    }

    @Test
    void longEventIdIs400() {
        assertThat(api.join("e".repeat(37), "alice").statusCode()).isEqualTo(400);
    }

    /** Event "x}:b" with user "c" has the same ticket key as event "x" with user "b}:c": ticket 1 of a fake queue in a real one. */
    @Test
    void ticketFromFakeEventCannotSkipTheQueue() {
        String real = eventId.substring(0, 8);
        for (int i = 0; i < 50; i++) api.join(real, "buyer-" + i);

        assertThat(api.join(real + "}:b", "c").statusCode()).isEqualTo(400);
        assertThat(api.status(real, "b}:c").statusCode()).isEqualTo(404);
    }

    @Test
    void frozenRedisReturns503Quickly() {
        var docker = redisContainer.getDockerClient();
        docker.pauseContainerCmd(redisContainer.getContainerId()).exec();
        try {
            long start = System.nanoTime();
            var res = api.join(eventId, "alice");
            assertThat(res.statusCode()).as(res.body()).isEqualTo(503);
            assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(10));
        } finally {
            docker.unpauseContainerCmd(redisContainer.getContainerId()).exec();
        }
    }
}
