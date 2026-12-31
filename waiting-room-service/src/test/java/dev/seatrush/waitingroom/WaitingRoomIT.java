package dev.seatrush.waitingroom;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.stream.IntStream;
import java.util.stream.LongStream;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.StringRedisTemplate;

/** Time moves by setting the queue's last update back, not by sleeping. One turn per second keeps real time out of the way. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(TestcontainersConfig.class)
class WaitingRoomIT {

    @Autowired
    StringRedisTemplate redis;

    private final String eventId = UUID.randomUUID().toString(); // a new event per test = an empty queue

    private WaitingRoom roomAdmitting(int perSecond) {
        return new WaitingRoom(redis, perSecond);
    }

    private void passTime(Duration time) {
        redis.opsForHash().increment("queue:{" + eventId + "}", "updatedAt", (double) -time.toMillis());
    }

    private long serving() {
        return Long.parseLong((String) redis.opsForHash().get("queue:{" + eventId + "}", "serving"));
    }

    private String ticketKey(String user) {
        return "ticket:{" + eventId + "}:" + user;
    }

    /** A queue of this many buyers in which nobody has been served and no time has passed. */
    private void fillQueue(int buyers) {
        WaitingRoom room = roomAdmitting(1);
        for (int i = 1; i <= buyers; i++) room.join(eventId, "user-" + i);
        redis.opsForHash().put("queue:{" + eventId + "}", "serving", "0");
        redis.opsForHash().put("queue:{" + eventId + "}", "updatedAt", String.valueOf(redisNow()));
    }

    private long redisNow() {
        return redis.execute((RedisCallback<Long>) c -> c.serverCommands().time());
    }

    @Test
    void placesFollowArrivalOrder() {
        WaitingRoom room = roomAdmitting(1);
        assertThat(room.join(eventId, "alice").position()).isEqualTo(1);
        assertThat(room.join(eventId, "bob").position()).isEqualTo(2);
        assertThat(room.join(eventId, "carol").position()).isEqualTo(3);
    }

    @Test
    void joiningAgainKeepsThePlace() {
        WaitingRoom room = roomAdmitting(1);
        room.join(eventId, "alice");
        assertThat(room.join(eventId, "alice").position()).isEqualTo(1);
        assertThat(room.join(eventId, "bob").position()).isEqualTo(2);
    }

    @Test
    void parallelJoinsGetDifferentNumbers() {
        WaitingRoom room = roomAdmitting(1);
        try (var threads = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int i = 1; i <= 1000; i++) {
                String user = "user-" + i;
                threads.execute(() -> room.join(eventId, user));
            }
        }
        List<String> keys = IntStream.rangeClosed(1, 1000).mapToObj(i -> ticketKey("user-" + i)).toList();
        assertThat(redis.opsForValue().multiGet(keys)).extracting(Long::valueOf)
                .containsExactlyInAnyOrderElementsOf(LongStream.rangeClosed(1, 1000).boxed().toList());
    }

    @Test
    void admitsAtTheSetRate() {
        fillQueue(1000);
        long start = System.nanoTime();
        passTime(Duration.ofSeconds(1));
        roomAdmitting(100).status(eventId, "user-1000");

        long realMillis = Duration.ofNanos(System.nanoTime() - start).toMillis();
        assertThat(serving()).isBetween(100L, 100 + realMillis / 10 + 5);
    }

    /** 5ms is 1.5 turns at this rate. Dropping the half each time would lose a third of all turns. */
    @Test
    void frequentPollingLosesNoTurns() {
        fillQueue(1000);
        long start = redisNow();
        WaitingRoom room = roomAdmitting(300);
        for (int i = 0; i < 200; i++) {
            passTime(Duration.ofMillis(5));
            room.status(eventId, "user-1000");
        }
        long passed = 200 * 5 + redisNow() - start; // the test's own time counts too, or it would hide lost turns
        room.status(eventId, "user-1000");
        assertThat(serving()).isGreaterThanOrEqualTo(passed * 300 / 1000 - 1);
    }

    @Test
    void quietTimeSavesUpNoTurns() {
        WaitingRoom room = roomAdmitting(1);
        room.join(eventId, "early");
        passTime(Duration.ofSeconds(10));
        assertThat(room.status(eventId, "early").orElseThrow().admitted()).isTrue();

        passTime(Duration.ofHours(1));
        for (int i = 1; i <= 100; i++) {
            assertThat(room.join(eventId, "late-" + i).position()).isEqualTo(i);
        }
    }

    @Test
    void pollingDoesNotExtendAnAdmittedTicket() throws InterruptedException {
        WaitingRoom room = roomAdmitting(1);
        room.join(eventId, "alice");
        passTime(Duration.ofSeconds(10));
        Instant first = room.status(eventId, "alice").orElseThrow().ticketExpiresAt();
        Thread.sleep(20);

        assertThat(room.status(eventId, "alice").orElseThrow().ticketExpiresAt()).isEqualTo(first);
        assertThat(room.join(eventId, "alice").ticketExpiresAt()).isEqualTo(first);
        assertThat(first.toEpochMilli() - redisNow()).isBetween(1L, Duration.ofSeconds(301).toMillis()); // 5 minutes after a turn that was 1s away
    }

    /** Otherwise buyers could stay away, save up their turns and all come in together (bug 026). */
    @Test
    void ticketEndsFiveMinutesAfterItsTurn() {
        WaitingRoom room = roomAdmitting(1);
        for (int i = 1; i <= 100; i++) room.join(eventId, "user-" + i);
        assertThat(secondsLeft(room.status(eventId, "user-100").orElseThrow())).isBetween(300 + 95L, 300 + 100L);

        passTime(Duration.ofSeconds(50));
        assertThat(secondsLeft(room.status(eventId, "user-100").orElseThrow())).isBetween(300 + 45L, 300 + 50L);
    }

    private long secondsLeft(Place place) {
        return (place.ticketExpiresAt().toEpochMilli() - redisNow()) / 1000;
    }

    @Test
    void expiredTicketRejoinsAtTheBack() {
        WaitingRoom room = roomAdmitting(1);
        room.join(eventId, "alice");
        passTime(Duration.ofSeconds(10));
        assertThat(room.status(eventId, "alice").orElseThrow().admitted()).isTrue();
        room.join(eventId, "bob");
        redis.delete(ticketKey("alice"));

        assertThat(room.status(eventId, "alice")).isEmpty();
        assertThat(room.join(eventId, "alice").position()).isEqualTo(2);
    }

    @Test
    void eventsHaveSeparateQueues() {
        WaitingRoom room = roomAdmitting(1);
        for (int i = 0; i < 10; i++) room.join(eventId, "user-" + i);
        assertThat(room.join(UUID.randomUUID().toString(), "alice").position()).isEqualTo(1);
    }

    @Test
    void rateBelowOneIsRefused() {
        assertThatThrownBy(() -> roomAdmitting(0)).isInstanceOf(IllegalArgumentException.class);
    }
}
