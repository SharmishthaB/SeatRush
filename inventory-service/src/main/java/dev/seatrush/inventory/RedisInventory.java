package dev.seatrush.inventory;

import java.time.Instant;
import java.util.List;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.Cursor;
import org.springframework.data.redis.core.ScanOptions;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Component;

/** Seat holds in Redis. Every key of one event carries the {eventId} hash tag (decision 016). */
@Component
public class RedisInventory {

    private static final RedisScript<String> CLAIM =
            RedisScript.of(new ClassPathResource("redis/claim.lua"), String.class);
    private static final RedisScript<Long> CONFIRM =
            RedisScript.of(new ClassPathResource("redis/confirm.lua"), Long.class);
    private static final RedisScript<Long> RELEASE =
            RedisScript.of(new ClassPathResource("redis/release.lua"), Long.class);

    private final StringRedisTemplate redis;
    private final long holdTtlSeconds;
    private final int userLimit;

    RedisInventory(StringRedisTemplate redis,
                   @Value("${seatrush.hold-ttl-seconds}") long holdTtlSeconds,
                   @Value("${seatrush.user-limit}") int userLimit) {
        this.redis = redis;
        this.holdTtlSeconds = holdTtlSeconds;
        this.userLimit = userLimit;
    }

    public void addSeats(String eventId, List<String> seatIds) {
        redis.opsForSet().add(seatsKey(eventId), seatIds.toArray(String[]::new));
    }

    public ClaimResult claim(String eventId, String seatId, String userId, String orderRef, Instant now) {
        String result = redis.execute(CLAIM,
                List.of(seatsKey(eventId), holdKey(eventId, seatId), userKey(eventId, userId)),
                seatId, orderRef, String.valueOf(now.toEpochMilli()),
                String.valueOf(holdTtlSeconds), String.valueOf(userLimit));
        return ClaimResult.valueOf(result);
    }

    /** Makes the hold permanent. False if this order no longer holds the seat. */
    public boolean confirm(String eventId, String seatId, String userId, String orderRef) {
        return redis.execute(CONFIRM, List.of(holdKey(eventId, seatId), userKey(eventId, userId)), orderRef, seatId) == 1;
    }

    public void release(String eventId, String seatId, String userId, String orderRef) {
        redis.execute(RELEASE, List.of(holdKey(eventId, seatId), userKey(eventId, userId)), orderRef, seatId);
    }

    /** Live holds of one event. SCAN, not KEYS, so Redis isn't blocked; for stats/tests only. */
    public long countHolds(String eventId) {
        long count = 0;
        try (Cursor<String> keys = redis.scan(ScanOptions.scanOptions().match(holdKey(eventId, "*")).count(1000).build())) {
            while (keys.hasNext()) {
                keys.next();
                count++;
            }
        }
        return count;
    }

    public long holdTtlSeconds() {
        return holdTtlSeconds;
    }

    private static String seatsKey(String eventId) { return "seats:{" + eventId + "}"; }
    private static String holdKey(String eventId, String seatId) { return "hold:{" + eventId + "}:" + seatId; }
    private static String userKey(String eventId, String userId) { return "user:{" + eventId + "}:" + userId; }
}
