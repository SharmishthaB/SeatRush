package dev.seatrush.inventory;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.Cursor;
import org.springframework.data.redis.core.RedisCallback;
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
    private static final RedisScript<Long> FREE_STRANDED =
            RedisScript.of(new ClassPathResource("redis/free-stranded.lua"), Long.class);
    private static final RedisScript<String> RESTORE =
            RedisScript.of(new ClassPathResource("redis/restore.lua"), String.class);

    static final int READ_BATCH = 1000;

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

    /** Returns how many were missing. */
    public long addSeats(String eventId, List<String> seatIds) {
        return redis.opsForSet().add(seatsKey(eventId), seatIds.toArray(String[]::new));
    }

    /** A quick look, not a claim: the seat can still be taken before claim() runs. */
    boolean isHeldByAnother(String eventId, String seatId, String orderRef) {
        String holder = redis.opsForValue().get(holdKey(eventId, seatId));
        return holder != null && !holder.equals(orderRef);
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

    /** secondsLeft is -1 for a sold seat, which has no expiry. */
    record RedisHold(String orderRef, long secondsLeft) {
        boolean sold() { return secondsLeft == -1; }
    }

    /** Every held or sold seat of every event, by key. */
    // shortcut: reads every held or sold seat; keep a sorted set of open holds when there are too many to scan.
    Map<String, RedisHold> allHolds() {
        Map<String, RedisHold> all = new HashMap<>();
        List<String> batch = new ArrayList<>();
        try (Cursor<String> keys = redis.scan(ScanOptions.scanOptions().match("hold:{*").count(READ_BATCH).build())) {
            while (keys.hasNext()) {
                batch.add(keys.next());
                if (batch.size() == READ_BATCH) {
                    readHolds(batch, all);
                    batch.clear();
                }
            }
        }
        readHolds(batch, all);
        return all;
    }

    /** Pipelined: sends every command before reading the answers, because waiting for each one took seconds (decision 035). */
    private void readHolds(List<String> keys, Map<String, RedisHold> into) {
        List<Object> answers = redis.executePipelined((RedisCallback<Object>) connection -> {
            for (String key : keys) {
                byte[] raw = key.getBytes(StandardCharsets.UTF_8);
                connection.stringCommands().get(raw);
                connection.keyCommands().ttl(raw);
            }
            return null; // required: the answers come from executePipelined
        });
        for (int i = 0; i < keys.size(); i++) { // two answers per key, in the order they were asked
            String orderRef = (String) answers.get(2 * i);
            long secondsLeft = (Long) answers.get(2 * i + 1);
            if (orderRef != null && secondsLeft != -2) into.put(keys.get(i), new RedisHold(orderRef, secondsLeft)); // -2 = just ended
        }
    }

    /** Puts a sale or live hold back: OK if nothing was wrong, RESTORED, or CONFLICT if a newer buyer holds the seat. */
    String restore(SeatOwner owner) {
        String end = owner.expiresAt() == null ? "sold" : String.valueOf(owner.expiresAt().toEpochMilli());
        return redis.execute(RESTORE,
                List.of(holdKey(owner.eventId(), owner.seatId()), userKey(owner.eventId(), owner.userId())),
                owner.orderRef(), owner.seatId(), end);
    }

    long countSeats(String eventId) {
        return redis.opsForSet().size(seatsKey(eventId));
    }

    /** False if the hold ended, was sold or now belongs to another order. */
    boolean freeStranded(String holdKey, String orderRef) {
        return redis.execute(FREE_STRANDED, List.of(holdKey), orderRef) == 1;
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
    static String holdKey(String eventId, String seatId) { return "hold:{" + eventId + "}:" + seatId; }
    private static String userKey(String eventId, String userId) { return "user:{" + eventId + "}:" + userId; }
}
