package dev.seatrush.inventory;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.IntStream;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.StringRedisTemplate;

@SpringBootTest
@Import(TestcontainersConfig.class)
class RedisInventoryIT {

    @Autowired RedisInventory inventory;
    @Autowired StringRedisTemplate redis;

    private final Instant now = Instant.now();
    private String eventId;

    @BeforeEach
    void freshEvent() {
        eventId = "ev-" + UUID.randomUUID(); // isolates tests sharing one Redis
        inventory.addSeats(eventId, IntStream.rangeClosed(1, 10).mapToObj(i -> "s" + i).toList());
    }

    @Test
    void claimFreeSeatHolds() {
        assertThat(inventory.claim(eventId, "s1", "alice", "o1", now)).isEqualTo(ClaimResult.HELD);
    }

    @Test
    void secondOrderOnSameSeatIsTaken() {
        inventory.claim(eventId, "s1", "alice", "o1", now);
        assertThat(inventory.claim(eventId, "s1", "bob", "o2", now)).isEqualTo(ClaimResult.TAKEN);
    }

    @Test
    void sameOrderRefIsAlreadyYours() {
        inventory.claim(eventId, "s1", "alice", "o1", now);
        assertThat(inventory.claim(eventId, "s1", "alice", "o1", now)).isEqualTo(ClaimResult.ALREADY_YOURS);
    }

    @Test
    void fifthHoldIsLimitExceeded() {
        for (int i = 1; i <= 4; i++) {
            assertThat(inventory.claim(eventId, "s" + i, "alice", "o" + i, now)).isEqualTo(ClaimResult.HELD);
        }
        assertThat(inventory.claim(eventId, "s5", "alice", "o5", now)).isEqualTo(ClaimResult.LIMIT_EXCEEDED);
    }

    @Test
    void expiredHoldsDoNotCountTowardLimit() {
        for (int i = 1; i <= 4; i++) inventory.claim(eventId, "s" + i, "alice", "o" + i, now);
        Instant later = now.plus(Duration.ofSeconds(inventory.holdTtlSeconds() + 1));
        assertThat(inventory.claim(eventId, "s5", "alice", "o5", later)).isEqualTo(ClaimResult.HELD);
    }

    @Test
    void unknownSeatIsNotFound() {
        assertThat(inventory.claim(eventId, "nope", "alice", "o1", now)).isEqualTo(ClaimResult.NOT_FOUND);
        assertThat(inventory.claim("no-such-event", "s1", "alice", "o1", now)).isEqualTo(ClaimResult.NOT_FOUND);
    }

    @Test
    void releaseOnlyRemovesOwnHold() {
        inventory.claim(eventId, "s1", "alice", "o1", now);
        inventory.release(eventId, "s1", "alice", "wrong-order");
        assertThat(inventory.claim(eventId, "s1", "bob", "o2", now)).isEqualTo(ClaimResult.TAKEN);

        inventory.release(eventId, "s1", "alice", "o1");
        assertThat(inventory.claim(eventId, "s1", "bob", "o2", now)).isEqualTo(ClaimResult.HELD);
    }

    /** Seconds until the key expires; -1 = never. */
    private long ttl(String key) {
        return redis.getExpire(key);
    }

    private void holdAndSell(String seatId, String userId, String orderRef) {
        assertThat(inventory.claim(eventId, seatId, userId, orderRef, now)).isEqualTo(ClaimResult.HELD);
        assertThat(inventory.confirm(eventId, seatId, userId, orderRef)).isTrue();
    }

    @Test
    void confirmRemovesExpiry() {
        holdAndSell("s1", "alice", "o1");
        assertThat(ttl("hold:{" + eventId + "}:s1")).isEqualTo(-1);
        assertThat(ttl("user:{" + eventId + "}:alice")).isEqualTo(-1);
    }

    @Test
    void confirmByOtherOrderIsRefused() {
        inventory.claim(eventId, "s1", "alice", "o1", now);
        assertThat(inventory.confirm(eventId, "s1", "bob", "o2")).isFalse();
        assertThat(ttl("hold:{" + eventId + "}:s1")).isPositive();
    }

    @Test
    void soldSeatsCountAfterHoldTtl() {
        for (int i = 1; i <= 4; i++) holdAndSell("s" + i, "alice", "o" + i);
        Instant later = now.plus(Duration.ofSeconds(inventory.holdTtlSeconds() + 1));
        assertThat(inventory.claim(eventId, "s5", "alice", "o5", later)).isEqualTo(ClaimResult.LIMIT_EXCEEDED);
    }

    /** A new hold must not put an expiry back on the user's list, or their sold seats would stop counting. */
    @Test
    void claimAfterSaleKeepsUserKey() {
        holdAndSell("s1", "alice", "o1");
        inventory.claim(eventId, "s2", "alice", "o2", now);
        assertThat(ttl("user:{" + eventId + "}:alice")).isEqualTo(-1);
    }

    @Test
    void releaseCannotFreeSoldSeat() {
        holdAndSell("s1", "alice", "o1");
        inventory.release(eventId, "s1", "alice", "o1");
        assertThat(inventory.claim(eventId, "s1", "bob", "o2", now)).isEqualTo(ClaimResult.TAKEN);
    }

    @Test
    void thousandParallelClaimsOnHundredSeatsHoldEachOnce() throws Exception {
        String ev = "ev-" + UUID.randomUUID();
        List<String> seats = IntStream.rangeClosed(1, 100).mapToObj(i -> "s" + i).toList();
        inventory.addSeats(ev, seats);

        List<Future<ClaimResult>> results = new ArrayList<>();
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int i = 0; i < 1000; i++) {
                String seat = seats.get(i % 100); // 10 distinct buyers race for every seat
                String user = "u" + i;
                results.add(pool.submit(() -> inventory.claim(ev, seat, user, "o-" + user, now)));
            }
        }
        long held = 0;
        for (Future<ClaimResult> r : results) if (r.get() == ClaimResult.HELD) held++;

        assertThat(held).isEqualTo(100);
        assertThat(inventory.countHolds(ev)).isEqualTo(100);
    }
}
