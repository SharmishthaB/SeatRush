package dev.seatrush.waitingroom;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Component;

/** Like the ticket machine at a bakery: take a number, then wait until "now serving" reaches it (decision 026). */
@Component
class WaitingRoom {

    private static final Duration WAITING_TICKET = Duration.ofHours(1); // since the last poll
    private static final Duration ADMITTED_TICKET = Duration.ofMinutes(5); // polling doesn't extend it
    private static final Duration QUEUE = Duration.ofHours(24); // since the last use

    @SuppressWarnings("rawtypes") // Redis returns an untyped list
    private static final RedisScript<List> QUEUE_SCRIPT =
            RedisScript.of(new ClassPathResource("redis/queue.lua"), List.class);

    private final StringRedisTemplate redis;
    private final int admitPerSecond;

    WaitingRoom(StringRedisTemplate redis, @Value("${seatrush.queue.admit-per-second}") int admitPerSecond) {
        if (admitPerSecond < 1) throw new IllegalArgumentException("seatrush.queue.admit-per-second must be at least 1");
        this.redis = redis;
        this.admitPerSecond = admitPerSecond;
    }

    /** Takes a number, or finds the one this user already has. */
    Place join(String eventId, String userId) {
        return find(eventId, userId, true).orElseThrow();
    }

    /** Empty if the user never joined, or their ticket expired. */
    Optional<Place> status(String eventId, String userId) {
        return find(eventId, userId, false);
    }

    private Optional<Place> find(String eventId, String userId, boolean join) {
        List<?> result = redis.execute(QUEUE_SCRIPT,
                List.of("queue:{" + eventId + "}", "ticket:{" + eventId + "}:" + userId),
                String.valueOf(admitPerSecond), join ? "1" : "0",
                millis(WAITING_TICKET), millis(ADMITTED_TICKET), millis(QUEUE));
        long position = (Long) result.get(0);
        if (position < 0) return Optional.empty();
        return Optional.of(new Place(position, Instant.ofEpochMilli((Long) result.get(1))));
    }

    private static String millis(Duration duration) {
        return String.valueOf(duration.toMillis());
    }
}
